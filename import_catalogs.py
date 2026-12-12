"""Import verified Gaia DR3 or LAMOST DR11 v2 catalogues into the local MySQL instance."""

import argparse
import csv
import fcntl
import gzip
import hashlib
import itertools
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time

import requests


STAGE = Path(os.environ.get("ASTRO_CATALOG_ROOT", "/mnt/data/yaoyao/astro-catalog-import"))
GAIA_DIR = STAGE / "gaia-dr3"
LAMOST_DIR = STAGE / "lamost-dr11-v2"
GAIA_BASE = "https://cdn.gea.esac.esa.int/Gaia/gdr3/gaia_source/"
LAMOST_FILE = "dr11_v2.0_LRS_catalogue.csv.gz"
LAMOST_URL = "https://www.lamost.org/dr11/v2.0/catdl?name=" + LAMOST_FILE
MYSQL = ["mysql", "--login-path=astro-import", "--protocol=socket", "--skip-reconnect",
         "--default-character-set=utf8mb4", "--batch", "--raw", "--skip-column-names"]
GAIA_FIELDS = "source_id ref_epoch ra dec parallax parallax_error pmra pmdec radial_velocity phot_g_mean_mag bp_rp".split()
LAMOST_FIELDS = "obsid gaia_source_id class subclass snrg snrr".split()
NUMBER = re.compile(r"[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
GAIA_NAME = re.compile(r"GaiaSource_[0-9]{6}-[0-9]{6}\.csv\.gz")


def verify_mount(schema):
    entries = [line.split() for line in Path("/proc/self/mountinfo").read_text().splitlines()]
    device = next((e[2] for e in entries if e[4] == "/mnt/data"), None)
    if not device or not any(e[2:5] == [device, "/astro-mysql/" + schema,
                                        "/var/lib/mysql/" + schema] for e in entries):
        raise RuntimeError(f"Missing catalogue bind mount for {schema}")
    for path in [STAGE, Path("/var/lib")]:
        if shutil.disk_usage(path).free < 8 * 1024**3:
            raise RuntimeError(f"Pausing before a new transaction: under 8 GiB free on {path}")


def md5(path):
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "md5").hexdigest()


def fetch(url, path, expected_hash=None, expected_size=None):
    if path.is_file():
        if expected_size is not None and path.stat().st_size != expected_size:
            raise ValueError(f"Size mismatch: {path}")
        if expected_hash is not None and md5(path) != expected_hash:
            raise ValueError(f"Checksum mismatch: {path}")
        return
    partial = path.with_suffix(path.suffix + ".downloading")
    for attempt in range(6):
        try:
            offset = partial.stat().st_size if partial.exists() else 0
            if not offset or offset != expected_size:
                headers = {"Accept-Encoding": "identity"}
                if offset:
                    headers["Range"] = f"bytes={offset}-"
                with requests.get(url, headers=headers, stream=True, timeout=(15, 90)) as response:
                    if response.status_code == 416 and partial.is_file():
                        if expected_hash and md5(partial) == expected_hash:
                            partial.replace(path)
                            return
                        partial.unlink()
                        raise ValueError("Invalid resume offset")
                    response.raise_for_status()
                    if response.status_code == 206:
                        if not response.headers.get("Content-Range", "").startswith(f"bytes {offset}-"):
                            raise ValueError("Unexpected Range response")
                    else:
                        offset = 0
                    with partial.open("ab" if offset else "wb") as handle:
                        for chunk in response.iter_content(1024**2):
                            handle.write(chunk)
            if expected_size is not None and partial.stat().st_size != expected_size:
                raise ValueError("Incomplete download")
            if expected_hash and md5(partial) != expected_hash:
                partial.unlink()
                raise ValueError("Checksum mismatch")
            partial.replace(path)
            return
        except (requests.RequestException, ValueError) as err:
            if attempt == 5:
                raise
            print(f"Retrying {path.name}: {err}", flush=True)
            time.sleep(min(3 * 2**attempt, 60))


def progress(schema):
    output = subprocess.check_output(MYSQL + [schema, "-e",
        "SELECT source_file,part_no,source_hash,row_count FROM import_progress"], text=True)
    result = {}
    for line in output.splitlines():
        name, part, digest, rows = line.split("\t")
        result[(name, int(part))] = digest, int(rows)
    return result


def selected_rows(path, fields):
    with gzip.open(path, "rt", encoding="utf-8-sig", newline="") as handle:
        header = next(line for line in handle if line.strip() and not line.startswith("#"))
        names = next(csv.reader([header]))
        indexes = [names.index(key) for key in fields]
        for row in csv.reader(handle):
            yield [row[i] for i in indexes]


def sql_row(values, fields):
    row = []
    for key, value in zip(fields, values):
        value = value.strip()
        if value in ("", "null", "NULL", r"\N"):
            row.append("NULL")
        elif key in ("class", "subclass"):
            row.append("X'" + value.encode("utf-8").hex() + "'")
        elif key == "gaia_source_id" and value in ("0", "-9999"):
            row.append("NULL")
        elif NUMBER.fullmatch(value):
            row.append(value)
        else:
            raise ValueError(f"Unexpected numeric format in {key}: {value!r}")
    return "(" + ",".join(row) + ")"


def import_part(schema, table, fields, rows, name, part, digest):
    verify_mount(schema)
    columns = ",".join(f"`{key}`" for key in fields)
    count = 0
    it = iter(rows)
    with tempfile.TemporaryFile(dir=STAGE, mode="w+b") as sql:
        sql.write(b"START TRANSACTION;\n")
        while batch := list(itertools.islice(it, 2000)):
            tuples = ",".join(sql_row(row, fields) for row in batch)
            sql.write(f"INSERT INTO {table} ({columns}) VALUES {tuples};\n".encode())
            count += len(batch)
        if not count:
            return 0
        file_literal = name.encode("ascii").hex()
        sql.write((f"INSERT INTO import_progress (source_file,part_no,row_count,source_hash)"
                   f" VALUES (X'{file_literal}',{part},{count},'{digest}');\nCOMMIT;\n").encode())
        sql.seek(0)
        subprocess.run(MYSQL + [schema], stdin=sql, check=True)
    print(f"{schema} committed {name} part {part}: {count:,} rows", flush=True)
    return count


def import_gaia(first_only):
    manifest = []
    for line in (GAIA_DIR / "_MD5SUM.txt").read_text().splitlines():
        digest, name = line.split()
        if GAIA_NAME.fullmatch(name) and re.fullmatch("[a-f0-9]{32}", digest):
            manifest.append((name, digest))
    if len({name for name, digest in manifest}) != 3386 or len(manifest) != 3386:
        raise ValueError("Unexpected Gaia manifest")
    done = progress("astro_gaia")
    for index, (name, digest) in enumerate(manifest[:1] if first_only else manifest):
        path = GAIA_DIR / name
        if (name, 0) in done:
            if done[name, 0][0] != digest:
                raise ValueError(f"Manifest changed for {name}")
        else:
            verify_mount("astro_gaia")
            fetch(GAIA_BASE + name, path, expected_hash=digest)
            import_part("astro_gaia", "gaia_source", GAIA_FIELDS, selected_rows(path, GAIA_FIELDS),
                        name, 0, digest)
        if index > 0:
            path.unlink(missing_ok=True)
    if not first_only:
        stats = progress("astro_gaia")
        total = sum(stats[name, 0][1] for name, digest in manifest)
        if total != 1811709771:
            raise ValueError(f"Unexpected Gaia total: {total}")
        print(f"Gaia DR3 complete: {total:,} rows", flush=True)


def import_lamost():
    path = LAMOST_DIR / LAMOST_FILE
    # A download started during catalogue staging can finish alongside the Gaia import.
    while not path.exists() and any(
            subprocess.run(["fuser", str(p)], capture_output=True).returncode == 0
            for p in LAMOST_DIR.glob(LAMOST_FILE + ".*.part")):
        time.sleep(30)
    fetch(LAMOST_URL, path, expected_size=1272433637)
    digest = md5(path)
    # Validate the gzip stream, including its CRC, before committing any rows.
    with gzip.open(path, "rb") as compressed:
        while compressed.read(4 * 1024**2):
            pass
    done = progress("astro_lamost")
    rows = selected_rows(path, LAMOST_FIELDS)
    part = 0
    total = 0
    while batch := list(itertools.islice(rows, 50000)):
        if (LAMOST_FILE, part) in done:
            if done[LAMOST_FILE, part] != (digest, len(batch)):
                raise ValueError(f"Changed LAMOST input at part {part}")
        else:
            import_part("astro_lamost", "lrs_catalogue", LAMOST_FIELDS, batch, LAMOST_FILE, part, digest)
        part += 1
        total += len(batch)
    if total != 11931197:
        raise ValueError(f"Unexpected LAMOST total: {total}")
    print(f"LAMOST DR11 v2 complete: {total:,} rows", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("catalogue", choices=["gaia", "gaia-first", "lamost"])
    catalogue = parser.parse_args().catalogue
    group = catalogue.split("-")[0]
    with (STAGE / f"{group}.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if group == "gaia":
            import_gaia(catalogue == "gaia-first")
        else:
            import_lamost()
