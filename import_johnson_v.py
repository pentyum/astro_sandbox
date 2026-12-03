"""Match Johnson V to the observatory working catalogue. Run --fetch to populate the reference cache."""
import argparse
import collections
import csv
import gzip
import hashlib
import itertools
import math
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import requests

from import_catalogs import MYSQL, STAGE

ROOT = STAGE / "observer-reference"
HIP_FILE = ROOT / "hip-main-heasarc.tdat.gz"
HIP_URL = "https://heasarc.gsfc.nasa.gov/FTP/heasarc/dbase/tdat_files/heasarc_hipparcos.tdat.gz"
SIMBAD = "https://simbad.cfa.harvard.edu/simbad/sim-tap/sync"
TAP_QUERY = """SELECT u.sid,i.oidref,b.otype,f.flux AS vmag,f.qual,f.system,f.bibcode,j.id AS alias
FROM TAP_UPLOAD.targets AS u JOIN ident AS i ON i.id=u.sid JOIN basic AS b ON b.oid=i.oidref
JOIN flux AS f ON f.oidref=i.oidref JOIN ident AS j ON j.oidref=i.oidref
WHERE f.filter='V' AND j.id LIKE 'Gaia DR3 %'"""
TAP_FIELDS = "sid oidref otype vmag qual system bibcode alias".split()
DB = MYSQL + ["astro_gaia"]


def catalogue():
    sql = "SELECT star_key,hip_id,ra_deg,dec_deg,epoch_jy,pmra,pmdec,g FROM observer_star ORDER BY star_key"
    data = subprocess.check_output(DB + ["-e", sql], text=True)
    return {key: vals for key, *vals in (line.split("\t") for line in data.splitlines())}


def simbad_files(stars, fetch):
    cache = ROOT / "johnson-v-simbad"
    cache.mkdir(exist_ok=True)
    keys = sorted(k for k in stars if k.isdigit())

    def batch(ids):
        digest = hashlib.sha256((TAP_QUERY + "\n" + "\n".join(ids)).encode()).hexdigest()
        dest = cache / (digest + ".csv.gz")
        if dest.exists():
            return dest
        if not fetch:
            raise RuntimeError(f"Missing reference batch {digest}. Run with --fetch.")
        payload = ('<VOTABLE version="1.3" xmlns="http://www.ivoa.net/xml/VOTable/v1.3"><RESOURCE><TABLE>'
                   '<FIELD name="sid" datatype="char" arraysize="*"/><DATA><TABLEDATA>'
                   + ''.join(f'<TR><TD>Gaia DR3 {key}</TD></TR>' for key in ids)
                   + '</TABLEDATA></DATA></TABLE></RESOURCE></VOTABLE>')
        for attempt in range(4):
            try:
                response = requests.post(SIMBAD, data=dict(REQUEST="doQuery", LANG="ADQL", FORMAT="votable/td",
                                         MAXREC=100000, UPLOAD="targets,param:file", QUERY=TAP_QUERY),
                                         files={"file": ("targets.xml", payload, "application/x-votable+xml")}, timeout=(15,240))
                response.raise_for_status()
                break
            except requests.RequestException:
                if attempt==3: raise
                time.sleep(2**attempt)
        root = ET.fromstring(response.content)
        status = root.findall(".//{*}INFO[@name='QUERY_STATUS']")
        if not status or any(s.get("value") != "OK" for s in status):
            raise RuntimeError(f"Incomplete SIMBAD reply: {[(s.get('value'),s.text) for s in status]}")
        table = root.find(".//{*}TABLE")
        names = [f.get("name").lower() for f in table.findall("{*}FIELD")]
        body = table.find(".//{*}TABLEDATA")
        if names != TAP_FIELDS or body is None:
            raise ValueError(f"Unexpected SIMBAD table format: {names}")
        expected = {"Gaia DR3 " + key for key in ids}
        with tempfile.NamedTemporaryFile(dir=cache,delete=False) as tmp:
            with gzip.open(tmp.name,"wt",newline="") as out:
                writer=csv.writer(out);writer.writerow(names)
                for row in body:
                    values=[td.text or "" for td in row]
                    if values[0] not in expected: raise ValueError("Unexpected source identifier")
                    writer.writerow(values)
        Path(tmp.name).replace(dest)
        return dest
    chunks = [keys[i:i+4000] for i in range(0,len(keys),4000)]
    with ThreadPoolExecutor(max_workers=2) as pool:
        return list(pool.map(batch,chunks))


def fetch_inputs(stars, fetch):
    if not HIP_FILE.exists() and fetch:
        r=requests.get(HIP_URL,timeout=(15,120));r.raise_for_status()
        gzip.decompress(r.content)
        tmp=HIP_FILE.with_suffix(".download");tmp.write_bytes(r.content);tmp.replace(HIP_FILE)
    if not HIP_FILE.exists(): raise FileNotFoundError(HIP_FILE)
    return simbad_files(stars, fetch)


def hipparcos():
    with gzip.open(HIP_FILE, "rt") as stream:
        for line in stream:
            if line.startswith("line[1] = "):
                fields=line.split("=",1)[1].split()
            if line.strip()=="<DATA>": break
        rows={}
        for line in stream:
            if line.startswith("<"): break
            r=dict(zip(fields,line.rstrip().split("|")))
            if r["hip_number"]:
                rows[r["hip_number"]]=r
    if len(rows)!=118218: raise ValueError(f"Incomplete Hipparcos catalogue: {len(rows)}")
    return rows


def unit(ra,dec,pmra,pmdec,years):
    a,d=map(math.radians,(float(ra),float(dec)))
    k=math.radians(years/3600000)
    east=0 if pmra=="NULL" else float(pmra)*k
    north=0 if pmdec=="NULL" else float(pmdec)*k
    u=(math.cos(d)*math.cos(a)-east*math.sin(a)-north*math.sin(d)*math.cos(a),
       math.cos(d)*math.sin(a)+east*math.cos(a)-north*math.sin(d)*math.sin(a),
       math.sin(d)+north*math.cos(d))
    n=math.hypot(*u)
    return tuple(v/n for v in u)


def hip_matches(stars,hips):
    # Use the full published association, including companions outside the working sample.
    owners=collections.defaultdict(set)
    with gzip.open(ROOT/"hip_dr3_match.csv.gz","rt") as f:
        for r in csv.DictReader(f): owners[r["original_ext_source_id"]].add(r["source_id"])
    radius=math.radians(2/3600)
    cells=collections.defaultdict(list)
    def cell(u): return tuple(math.floor(x/radius) for x in u)
    for k,(hip,ra,dec,epoch,ma,md,g) in stars.items():
        if hip!="NULL": owners[hip].add(k)
        u=unit(ra,dec,ma,md,1991.25-float(epoch))
        cells[cell(u)].append((k,u))
    matches={};reasons={};offered=collections.defaultdict(list)
    for h,r in hips.items():
        linked=owners[h]
        if linked:
            for k in linked:
                if k not in stars: continue
                if len(linked)==1: offered[k].append((h,"HIP ID"))
                else: reasons[k]="HIP shared ID"
            continue
        if not r["ra_deg"].strip() or not r["dec_deg"].strip():continue
        u=unit(r["ra_deg"],r["dec_deg"],0,0,0);base=cell(u);near=[]
        for delta in itertools.product((-1,0,1),repeat=3):
            for k,v in cells.get(tuple(a+b for a,b in zip(base,delta)),()):
                if math.dist(u,v)<=radius: near.append(k)
        if len(near)==1 and stars[near[0]][0]=="NULL":
            offered[near[0]].append((h,"unique J1991.25 position"))
    for k,opts in offered.items():
        if len(opts)!=1 or k in reasons:
            reasons[k]="HIP ambiguous"
            continue
        h,method=opts[0]
        r=hips[h]
        if r["mag_ref_dbl"].strip(): reasons[k]="HIP combined light"
        elif not r["vmag"].strip(): reasons[k]="HIP no V"
        else: matches[k]=(float(r["vmag"]),"Hipparcos",h,"1997HIP...C......0E",r["vmag_source"].strip(),method)
    return matches,reasons


def reconcile(stars,files):
    matches,reasons=hip_matches(stars,hipparcos())
    hip_count=len(matches)
    rejected=collections.Counter()
    overlaps=[]
    for path in files:
        by_source=collections.defaultdict(list)
        with gzip.open(path,"rt") as f:
            for r in csv.DictReader(f):by_source[r["sid"].removeprefix("Gaia DR3 ")].append(r)
        for k,rows in by_source.items():
            r=rows[0]
            why=None
            if len(rows)!=1 or r["alias"]!=r["sid"]:why="SIMBAD ambiguous ID"
            elif r["otype"] in {"**","**?","Mul","Cl*","As*"}:why="SIMBAD composite object"
            elif r["system"]!="V" or r["qual"].strip() not in {"A","B","C","D"} or not r["bibcode"].strip():why="SIMBAD quality or system"
            elif not r["vmag"] or not math.isfinite(float(r["vmag"])):why="SIMBAD no V"
            elif k in reasons and reasons[k] in {"HIP shared ID","HIP combined light","HIP ambiguous"}:why="ambiguous component photometry"
            if why:
                if k not in matches:reasons[k]=why
                rejected[why]+=1
            elif k not in matches:
                matches[k]=(float(r["vmag"]),"SIMBAD",r["oidref"],r["bibcode"],r["qual"],"Gaia DR3 ID")
            else:overlaps.append(abs(matches[k][0]-float(r["vmag"])))
    print("HIP:",hip_count,"SIMBAD additions:",len(matches)-hip_count,"overlap:",len(overlaps),
          "median |delta V|:",sorted(overlaps)[len(overlaps)//2] if overlaps else None)
    return matches,reasons


def publish(stars,matches,reasons):
    if not stars or not matches:
        raise ValueError("Cannot publish an empty Johnson V catalogue")
    # Only this supplement is synchronized. The catalogue, systems and archived steps are untouched.
    schema="""CREATE TABLE IF NOT EXISTS observer_johnson_v (
        star_key VARCHAR(32) PRIMARY KEY, v_mag DOUBLE NULL, source_catalog VARCHAR(16), source_ref VARCHAR(40),
        bibcode VARCHAR(32), quality_flag VARCHAR(8), match_method VARCHAR(40), missing_reason VARCHAR(64)
        ) ENGINE=InnoDB"""
    def lit(value):
        if value is None:return "NULL"
        if isinstance(value,float):return repr(value)
        return "X'"+str(value).encode().hex()+"'"
    with tempfile.TemporaryFile(mode="w+",dir=ROOT) as sql:
        print(schema+"; CREATE TEMPORARY TABLE new_v LIKE observer_johnson_v;",file=sql)
        keys=iter(stars)
        while batch:=list(itertools.islice(keys,1000)):
            rows=[]
            for k in batch:
                values=(k,*matches[k],None) if k in matches else (k,None,None,None,None,None,None,reasons.get(k,"no accepted catalogue V"))
                rows.append("("+",".join(map(lit,values))+")")
            print("INSERT INTO new_v VALUES "+",".join(rows)+";",file=sql)
        print("START TRANSACTION; DELETE FROM observer_johnson_v; INSERT INTO observer_johnson_v SELECT * FROM new_v; COMMIT;",file=sql)
        sql.seek(0);subprocess.run(DB,stdin=sql,check=True)
    subprocess.run(DB+["-e","""SELECT bins.label,COUNT(*),COUNT(j.v_mag),COUNT(*)-COUNT(j.v_mag),
        SUM(j.source_catalog='Hipparcos'),SUM(j.source_catalog='SIMBAD')
        FROM observer_star s LEFT JOIN observer_johnson_v j USING(star_key)
        JOIN (SELECT 'G<=6' label,6 lim UNION ALL SELECT 'G<=8',8 UNION ALL SELECT 'all',1000) bins ON s.g<=bins.lim
        GROUP BY bins.label ORDER BY MIN(bins.lim)"""],check=True)

    # An inspectable list with positions, independent of any Agent run or anonymous row numbering.
    output=ROOT/"johnson-v-missing.tsv.gz"
    with tempfile.NamedTemporaryFile(dir=ROOT,delete=False) as tmp:
        with gzip.open(tmp.name,"wt",newline="") as f:
            report=csv.writer(f,delimiter="\t");report.writerow(["star_key","hip_id","ra_deg","dec_deg","epoch_jy","g","reason"])
            for k in sorted(stars,key=lambda star:float(stars[star][-1])):
                if k not in matches:
                    h,ra,dec,t,_,_,g=stars[k]
                    report.writerow([k,h,ra,dec,t,g,reasons.get(k,"no accepted catalogue V")])
    Path(tmp.name).replace(output)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fetch",action="store_true")
    args=parser.parse_args()
    stars=catalogue();files=fetch_inputs(stars,args.fetch)
    matches,reasons=reconcile(stars,files)
    publish(stars,matches,reasons)
