"""Build the application's read-only Cartesian working grids from the published posterior means."""
import csv
import hashlib
import io
import json
import os
import sys
import tempfile
from contextlib import ExitStack
from pathlib import Path
from zipfile import ZipFile

from astropy.io import fits
from astropy_healpix import lonlat_to_healpix
from astropy import units as u
import h5py
import numpy as np

from import_catalogs import STAGE
import requests

ROOT=STAGE/"extinction"
OUT=ROOT/"runtime"
def verified(path,digest):
    with path.open("rb") as f:
        if hashlib.file_digest(f,"md5").hexdigest()!=digest: raise ValueError(f"Checksum mismatch: {path}")

class PublishedReader(io.RawIOBase):
    """Virtual read-only file for development while the archive finishes streaming.

    Bytes beyond the locally received prefix are fetched by validated HTTP ranges.
    Neither missing bytes nor a partially fetched uncertainty cube is treated as data.
    """
    def __init__(self, path, size):
        self.local=path.open("rb"); self.length=size; self.pos=0; self.blocks={}
        self.url=f"https://zenodo.org/records/{path.parent.name}/files/{path.name.removesuffix('.downloading')}?download=1"
    def readable(self):return True
    def seekable(self):return True
    def tell(self):return self.pos
    def seek(self,pos,whence=0):
        self.pos=pos if whence==0 else (self.pos if whence==1 else self.length)+pos
        return self.pos
    def readinto(self,buf):
        todo=min(len(buf),self.length-self.pos); copied=0
        while copied<todo:
            avail=os.fstat(self.local.fileno()).st_size-self.pos
            if avail>0:
                self.local.seek(self.pos);b=self.local.read(min(avail,todo-copied))
            else:
                a=self.pos//1048576*1048576;end=min(a+1048576,self.length)-1
                if a not in self.blocks:
                    r=requests.get(self.url,headers={"Range":f"bytes={a}-{end}","Accept-Encoding":"identity"},timeout=60)
                    r.raise_for_status()
                    if r.headers.get("Content-Range")!=f"bytes {a}-{end}/{self.length}" or len(r.content)!=end+1-a:raise ValueError("Range mismatch")
                    self.blocks[a]=r.content
                b=self.blocks[a][self.pos-a:self.pos-a+todo-copied]
            buf[copied:copied+len(b)]=b;copied+=len(b);self.pos+=len(b)
        return copied
    def close(self):
        self.local.close();super().close()

def build(available=False):
    OUT.mkdir(exist_ok=True)
    tmp=lambda stem: OUT/f"{stem}.{os.getpid()}.tmp"
    near=ROOT/"3993082/mean_std.h5"
    far=ROOT/"10658339/mean_and_std_healpix.fits"
    if not available:
        verified(near,"1ea998fdaef58f53da639356362223ba")
        verified(far,"10c823a5fcf81b47b6e15530bcdf54dc")
    with ZipFile(ROOT/"Fitz19_EDR3_extinctionlawcoefficients.zip") as z:
        rows=csv.DictReader(io.TextIOWrapper(z.open("Fitz19_EDR3_MainSequence.csv")))
        k=next(r for r in rows if r["Kname"]=="kG" and r["Xname"]=="BPRP")
        kg=sum(float(k[c])*.82**i for i,c in enumerate(["Intercept","X","X2","X3"]))
    with ExitStack() as stack:
        src=near if near.exists() else stack.enter_context(PublishedReader(near.with_suffix(".h5.downloading"),2365636096))
        h=stack.enter_context(h5py.File(src,"r"))
        assert h["mean"].shape==(740,740,540)
        # At integer coordinates average the neighbouring eight published cell centres.
        expanded=h["mean"][297:443,297:443,197:343]
        cube=sum(expanded[i:i+145,j:j+145,k:k+145] for i in (0,1) for j in (0,1) for k in (0,1))/8
        a0=cube*(2.5/np.log(10))/kg
        assert np.isfinite(a0).all() and a0.min()>=0
        a0.astype("<f4").tofile(tmp("inner"))
    curve=np.loadtxt(ROOT/"7811871/extinction_curve.txt",skiprows=1)
    r550=float(np.interp(550,curve[:,0],curve[:,1]))
    with ExitStack() as stack:
        raw=far if far.exists() else far.with_suffix(".fits.downloading")
        src=far if far.exists() else stack.enter_context(PublishedReader(raw,3252715200))
        hdus=stack.enter_context(fits.open(src,memmap=far.exists()))
        hdu=hdus["MEAN"]
        offset=hdu.fileinfo()["datLoc"]
        shape=(hdu.header["NAXIS2"],hdu.header["NAXIS1"])
        assert raw.stat().st_size>=offset+4*np.prod(shape)
        mean=np.memmap(raw,mode="r",dtype=">f4",offset=offset,shape=shape)
        radii=next(h.data["radial pixel centers"] for h in hdus if isinstance(h,fits.BinTableHDU) and "radial pixel centers" in h.columns.names).ravel()
        assert mean.shape==(len(radii),786432) and np.all(np.diff(radii)>0)
        axis=np.arange(-1250,1251,10,dtype="f8");y,z=np.meshgrid(axis,axis,indexing="ij")
        with (tmp("outer")).open("wb") as f:
            for x in axis:
                radius=np.sqrt(x*x+y*y+z*z)
                safe=np.maximum(radius,1.e-20)
                pix=lonlat_to_healpix(np.arctan2(y,x)*u.rad,np.arcsin(np.clip(z/safe,-1,1))*u.rad,256,order="nested")
                right=np.clip(np.searchsorted(radii,radius),1,len(radii)-1);left=right-1
                weight=np.clip((radius-radii[left])/(radii[right]-radii[left]),0,1)
                layer=(mean[left,pix]*(1-weight)+mean[right,pix]*weight)*r550
                layer[radius>1250]=0
                if not np.isfinite(layer).all() or layer.min()<0:raise ValueError("Invalid differential extinction")
                layer.astype("<f4").tofile(f)
    # Publish both grids together. Readers resolve the generation once before mapping either grid.
    generation=Path(tempfile.mkdtemp(prefix="grids-",dir=OUT))
    for name in ("inner","outer"):tmp(name).replace(generation/(name+".f32"))
    metadata=dict(published_md5_verified=not available,units="A0 mag/pc",coordinates="heliocentric Galactic XYZ; x points to the Galactic centre",
        inner=dict(source="doi:10.5281/zenodo.3993082",grid_pc=1,reference_kg=kg),
        outer=dict(source="doi:10.5281/zenodo.10658339",grid_pc=10,zgr_A550_per_E=r550),
        normalization="Inner G optical depth converted for an intrinsic BP-RP=0.82 reference. Outer ZGR E scaled to A(550nm). Differential extinction outside 1250 pc is held fixed.",
        radial_centers_pc=[float(radii[0]),float(radii[-1])])
    (generation/"metadata.json").write_text(json.dumps(metadata,indent=2)+"\n")
    pointer=tmp("current")
    pointer.symlink_to(generation.name, target_is_directory=True)
    pointer.replace(OUT/"current")
    print(metadata,flush=True)

if __name__=="__main__":build("--available-means" in sys.argv)
