"""Materialize the bounded all-sky input for the observatory from the verified survey extracts."""
import csv
import gzip
import itertools
import subprocess
import tempfile
import sys
from pathlib import Path

from import_catalogs import MYSQL, STAGE

ROOT = STAGE / "observer-reference"
COLS = "star_key hip_id ra_deg dec_deg epoch_jy plx_mas pmra pmdec rv g bp rp a0 ag abp arp reddening teff radius_solar mass_solar spec host_ok provenance".split()

def rows(name):
    p = ROOT / name
    with (gzip.open(p, "rt") if name.endswith(".gz") else p.open()) as f:
        yield from csv.DictReader(f, delimiter="\t" if name.endswith(".tsv") else ",")

def build():
    ap = {r["source_id"]: r for p in ["irsa-near-ap.csv.gz", "irsa-bright-ap.csv.gz", "irsa-guard-ap.csv.gz"] for r in rows(p)}
    stars = {}
    for name in ["gaia_g9.csv.gz", "gaia-25pc-base.csv.gz", "dust_guard_G6_R10.csv.gz"]:
        for r in rows(name):
            if not r["phot_g_mean_mag"]: continue
            k = r["source_id"]
            a = ap.get(k, {})
            if r["ag_gspphot"] and not a.get("abp_gspphot"):
                raise ValueError(f"Missing priority AP result for {k}")
            stars[k] = dict(star_key=k, ra_deg=r["ra"], dec_deg=r["dec"], epoch_jy=2016,
                plx_mas=r["parallax"], pmra=r["pmra"], pmdec=r["pmdec"], rv=r["radial_velocity"],
                g=r["phot_g_mean_mag"], bp=r["phot_bp_mean_mag"], rp=r["phot_rp_mean_mag"],
                ag=r["ag_gspphot"], reddening=r["ebpminrp_gspphot"], abp=a.get("abp_gspphot"),
                arp=a.get("arp_gspphot"), a0=a.get("azero_gspphot"), teff=r["teff_gspphot"],
                radius_solar=a.get("radius_gspphot"), mass_solar=a.get("mass_flame"), provenance="Gaia DR3")
    for r in rows("bright_near_supplement.tsv"):
        k=r["gaia_id"] or r["record_key"]
        if k not in stars:
            stars[k] = dict(star_key=k, hip_id=r["hip_id"], ra_deg=r["ra_deg"], dec_deg=r["dec_deg"],
                epoch_jy=r["ref_epoch_jy"], plx_mas=r["parallax_mas"], pmra=r["pmra_masyr"],
                pmdec=r["pmdec_masyr"], rv=r["rv_kms"], g=r["g_mag"], bp=r["bp_mag"], rp=r["rp_mag"],
                spec=r["spectral_type"], provenance=r["g_origin"])
    for r in rows("matched_parallax_fallback.tsv"):
        s=stars.get(r["gaia_id"])
        if s and float(s.get("plx_mas") or 0)<=0:
            s["plx_mas"]=r["parallax_mas"]
    for r in rows("hip_dr3_match.csv.gz"):
        if s:=stars.get(r["source_id"]): s.setdefault("hip_id",r["original_ext_source_id"])
    hp={r["hipno"]:r["SpType"] for r in rows("hip_gavo.csv.gz")}
    sp={r["source_id"]:r["subclass"] for r in rows("lamost-types.tsv")}
    nearby={r["source_id"] for r in rows("gcns.csv.gz") if float(r["gcns_prob"] or 0)>.5}
    for k,s in stars.items():
        s["spec"]=sp.get(k) or s.get("spec") or hp.get(s.get("hip_id"))
        s["host_ok"]=int(float(s.get("plx_mas") or 0)>=100.0 and
            (k in nearby or s.get("provenance")!="Gaia DR3"))
    if len(stars)!=187643: raise ValueError(f"Coverage sample changed: {len(stars)}")
    return stars

def literal(v):
    if v is None or v=="": return "NULL"
    return "X'"+str(v).encode().hex()+"'"

if __name__=="__main__":
    stars=build()
    # Text literals are UTF-8; canonical numeric columns use verified numeric tokens.
    strings={"star_key","spec","provenance"}
    def value(row,k):
        v=row.get(k)
        if k in strings or v is None or v=="": return literal(v)
        return str(float(v))
    db=MYSQL+["astro_gaia"]
    subprocess.run(db+["-e","""CREATE TABLE IF NOT EXISTS observer_star (
        star_key VARCHAR(32) PRIMARY KEY, hip_id INT, ra_deg DOUBLE, dec_deg DOUBLE,
        epoch_jy DOUBLE, plx_mas DOUBLE, pmra DOUBLE, pmdec DOUBLE, rv DOUBLE,
        g DOUBLE, bp DOUBLE, rp DOUBLE, a0 DOUBLE, ag DOUBLE, abp DOUBLE, arp DOUBLE,
        reddening DOUBLE, teff DOUBLE, radius_solar DOUBLE, mass_solar DOUBLE, spec VARCHAR(64),
        host_ok BOOLEAN, provenance VARCHAR(80)) ENGINE=InnoDB"""],check=True)
    if "--append-guard" in sys.argv:
        ids={r["source_id"] for r in rows("dust_guard_G6_R10.csv.gz")}
        stars={k:v for k,v in stars.items() if k in ids}
    with tempfile.TemporaryFile(mode="w+b",dir=STAGE) as sql:
        sql.write(b"START TRANSACTION;\n")
        it=iter(stars.values())
        while batch:=list(itertools.islice(it,2000)):
            vals=",".join("("+",".join(value(s,k) for k in COLS)+")" for s in batch)
            suffix=""
            if "--append-guard" in sys.argv:
                suffix=" AS fresh ON DUPLICATE KEY UPDATE "+",".join(k+"=fresh."+k for k in COLS if k not in ("star_key","hip_id","spec"))
            sql.write(("INSERT INTO observer_star ("+",".join(COLS)+") VALUES "+vals+suffix+";\n").encode())
        sql.write(b"COMMIT;\n");sql.seek(0);subprocess.run(db,stdin=sql,check=True)
    print("Observer catalogue:",len(stars),"sources")
