"""Join matched Gaia DR3 source/AP shards and commit the new columns to MySQL."""

import argparse
from collections import deque
from concurrent.futures import ThreadPoolExecutor
import csv
import fcntl
import gzip
import itertools
from pathlib import Path
import re
import subprocess
import tempfile

import duckdb

from import_catalogs import GAIA_BASE, GAIA_DIR, MYSQL, STAGE, fetch, verify_mount


WORK = STAGE / "gaia-multiband"
AP_DIR = STAGE / "gaia-extinction-dr3"
AP_BASE = GAIA_BASE.removesuffix("gaia_source/") + "Astrophysical_parameters/astrophysical_parameters/"
PHOT = ["phot_bp_mean_mag", "phot_rp_mean_mag"]
EXT = ["azero_gspphot", "ag_gspphot", "abp_gspphot", "arp_gspphot", "ebpminrp_gspphot"]
FIELDS = ["source_id", *PHOT, *EXT]
DB = MYSQL + ["astro_gaia"]
FIRST = "000000-003111"


def manifest(folder, prefix):
    entries = {}
    for line in (folder / "_MD5SUM.txt").read_text().splitlines():
        digest, name = line.split()
        if name == "_MD5SUM.txt":
            continue
        match = re.fullmatch(prefix + r"_([0-9]{6}-[0-9]{6})\.csv\.gz", name)
        if not match or not re.fullmatch("[0-9a-f]{32}", digest) or match[1] in entries:
            raise ValueError(f"Invalid manifest entry: {line}")
        entries[match[1]] = digest
    if len(entries) != 3386:
        raise ValueError(f"Incomplete manifest: {folder}")
    return entries


def query(sql):
    return subprocess.check_output(DB + ["-e", sql], text=True).splitlines()


def project(con, table, path, fields):
    with gzip.open(path, "rt", newline="") as stream:
        header = next(line for line in stream if line.strip() and not line.startswith("#"))
    names = next(csv.reader([header]))
    types = {k: "VARCHAR" for k in names}
    for k in fields:
        if k not in types:
            raise ValueError(f"{k} missing from {path.name}")
        types[k] = "BIGINT" if k == "source_id" else "FLOAT"
    con.execute(f"""CREATE TEMP TABLE {table} AS SELECT {','.join(fields)}
        FROM read_csv(?, columns={types}, header=true, comment='#', auto_detect=false,
                      delim=',', nullstr='null')""", [str(path)])


def prepare(shard, src_hash, ap_hash, expected):
    verify_mount("astro_gaia")
    src_name = f"GaiaSource_{shard}.csv.gz"
    src_path = (GAIA_DIR if shard == FIRST else WORK) / src_name
    ap_name = f"AstrophysicalParameters_{shard}.csv.gz"
    ap_path = AP_DIR / ap_name
    fetch(GAIA_BASE + src_name, src_path, expected_hash=src_hash)
    fetch(AP_BASE + ap_name, ap_path, expected_hash=ap_hash)
    sql_file = tempfile.TemporaryFile(dir=WORK, mode="w+b")
    try:
        with duckdb.connect(config={"threads": 2, "memory_limit": "600MB",
                                    "temp_directory": str(WORK / ("spill-" + shard))}) as con:
            project(con, "phot", src_path, ["source_id", *PHOT])
            project(con, "ap", ap_path, ["source_id", *EXT])
            # Keep every Gaia source, including sources with no GSP-Phot estimate.
            con.execute("CREATE TEMP TABLE combined AS SELECT phot.*, " + ",".join(EXT) +
                        " FROM phot LEFT JOIN ap USING (source_id)")
            counts = con.execute("SELECT count(*), " +
                                 ",".join(f"count({k})" for k in [*PHOT, *EXT]) +
                                 " FROM combined").fetchone()
            if counts[0] != expected:
                raise ValueError(f"{shard}: {counts[0]} joined rows, expected {expected}")
            ap_counts = con.execute("SELECT " + ",".join(f"count({k})" for k in EXT) +
                                    " FROM ap").fetchone()
            if counts[3:] != ap_counts:
                raise ValueError(f"{shard}: extinction values lost in the join")
            # All tuple elements originate from typed integer/float columns.
            elements = ",".join(f"coalesce({k}::VARCHAR, 'NULL')" for k in FIELDS)
            result = con.execute(f"SELECT concat('(',concat_ws(',',{elements}),')') "
                                 "FROM combined ORDER BY source_id")
            sql_file.write(b"START TRANSACTION;\n")
            prefix = ("INSERT INTO gaia_photometry (" + ",".join(FIELDS) + ") VALUES ").encode()
            while rows := result.fetchmany(4000):
                sql_file.write(prefix + ",".join(r[0] for r in rows).encode() + b";\n")
            stats = ",".join(map(str, counts))
            sql_file.write(("INSERT INTO photometry_import_progress VALUES "
                            f"('{shard}','{src_hash}','{ap_hash}',{stats},CURRENT_TIMESTAMP);\n"
                            "COMMIT;\n").encode())
        sql_file.seek(0)
        return sql_file, counts[0], (src_path, ap_path)
    except BaseException:
        sql_file.close()
        raise


def run(first_only):
    gaia = manifest(GAIA_DIR, "GaiaSource")
    ap = manifest(AP_DIR, "AstrophysicalParameters")
    if gaia.keys() != ap.keys():
        raise ValueError("Inconsistent ESA sky partitions")
    expected = {}
    for line in query("SELECT source_file,row_count,source_hash FROM import_progress WHERE part_no=0"):
        name, count, digest = line.split("\t")
        shard = name.removeprefix("GaiaSource_").removesuffix(".csv.gz")
        if gaia[shard] != digest:
            raise ValueError(f"Base catalogue checksum mismatch: {shard}")
        expected[shard] = int(count)
    if expected.keys() != gaia.keys() or sum(expected.values()) != 1811709771:
        raise ValueError("Incomplete base catalogue")
    done = set()
    for line in query("SELECT shard,source_md5,ap_md5,row_count FROM photometry_import_progress"):
        shard, d1, d2, count = line.split("\t")
        if (d1, d2, int(count)) != (gaia[shard], ap[shard], expected[shard]):
            raise ValueError(f"Invalid checkpoint: {shard}")
        done.add(shard)
        if shard != FIRST:
            (WORK / f"GaiaSource_{shard}.csv.gz").unlink(missing_ok=True)
            (AP_DIR / f"AstrophysicalParameters_{shard}.csv.gz").unlink(missing_ok=True)
    todo = iter(s for s in ([FIRST] if first_only else sorted(gaia)) if s not in done)
    # Prepare a bounded number of shards concurrently; write to the shared DB in ID order.
    with ThreadPoolExecutor(max_workers=3) as pool:
        pending = deque()
        def submit(shard):
            return shard, pool.submit(prepare, shard, gaia[shard], ap[shard], expected[shard])
        pending.extend(submit(s) for s in itertools.islice(todo, 3))
        while pending:
            shard, task = pending.popleft()
            sql_file, count, paths = task.result()
            with sql_file:
                verify_mount("astro_gaia")
                subprocess.run(DB, stdin=sql_file, check=True)
            if shard != FIRST:
                for path in paths:
                    path.unlink()
            print(f"Committed {shard}: {count:,} sources", flush=True)
            following = next(todo, None)
            if following:
                pending.append(submit(following))
    if not first_only:
        totals = query("SELECT COUNT(*),SUM(row_count),SUM(n_bp),SUM(n_rp),SUM(n_a0),"
                       "SUM(n_ag),SUM(n_abp),SUM(n_arp),SUM(n_ebprp) FROM photometry_import_progress")
        actual = tuple(map(int, totals[0].split("\t")))
        if actual != (3386, 1811709771, 1542033472, 1554997939, *([470759263] * 5)):
            raise ValueError(f"Release count verification failed: {actual}")
        print(f"Gaia DR3 multiband import verified: {actual}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--first", action="store_true")
    args = parser.parse_args()
    WORK.mkdir(exist_ok=True)
    with (WORK / "import.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        run(args.first)
