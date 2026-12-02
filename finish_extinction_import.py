"""Resume reference archives after reboot; replace the working dust grids after published checksum verification."""
import fcntl
import json
import subprocess
import time

from import_catalogs import STAGE, fetch
from prepare_dust_grids import build

root=STAGE/"extinction"
with (root/"finish.lock").open("a") as lock:
    fcntl.flock(lock,fcntl.LOCK_EX)
    meta=root/"runtime/metadata.json"
    if not (meta.exists() and json.loads(meta.read_text()).get("published_md5_verified")
            and (root/"runtime/inner.f32").is_file() and (root/"runtime/outer.f32").is_file()):
        for rid,name,checksum,size in [
            ("3993082","mean_std.h5","1ea998fdaef58f53da639356362223ba",2365636096),
            ("10658339","mean_and_std_healpix.fits","10c823a5fcf81b47b6e15530bcdf54dc",3252715200)
        ]:
            p=root/rid/name
            pending=p.with_suffix(p.suffix+".downloading")
            while not p.is_file() and pending.exists() and subprocess.run(["fuser",str(pending)],capture_output=True).returncode==0:
                time.sleep(20)
            fetch(f"https://zenodo.org/records/{rid}/files/{name}?download=1",p,checksum,size)
        # A running staging job may already be doing the checksum and grid conversion.
        if not (meta.exists() and json.loads(meta.read_text()).get("published_md5_verified")):
            build()
