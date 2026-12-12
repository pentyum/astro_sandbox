"""Validate submitted ZIPs and open run-scoped, temporary workspaces for offline review."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile
import zlib
from uuid import UUID

UPLOAD_LIMIT = 100 * 1024**2
EXPANDED_LIMIT = 1024**3
ENTRY_LIMIT = 10000
ROOT = Path(os.environ.get("ASTRO_CODE_AUDIT_ROOT", Path(__file__).resolve().parents[1] / "code_audit"))


def read_archive(source, destination=None):
    """Always consume member streams to verify CRC. Only create ordinary files in a fresh directory."""
    if os.fstat(source.fileno()).st_size > UPLOAD_LIMIT:
        raise ValueError("ZIP 超过 100 MiB")
    with zipfile.ZipFile(source) as archive:
        entries = archive.infolist()
        if len(entries) > ENTRY_LIMIT or sum(e.file_size for e in entries) > EXPANDED_LIMIT:
            raise ValueError("ZIP 超过展开上限（1 GiB 或 10000 项）")
        files, directories, seen = set(), set(), set()
        for entry in entries:
            name = entry.orig_filename
            path = name.removesuffix("/") if entry.is_dir() else name
            parts = path.split("/")
            if (any(p in ("", ".", "..") for p in parts) or "\\" in name or ":" in name
                    or any(ord(char) < 32 for char in name)):
                raise ValueError("ZIP 包含不安全的文件路径")
            if any(p in {".astro-run.json", ".astro.lock", ".env", ".git", "astro_mysql_pw.txt"}
                   or p.startswith((".astro-run-", ".env.")) for p in parts):
                raise ValueError("ZIP 包含凭据、运行状态或 Git 元数据")
            kind = stat.S_IFMT(entry.external_attr >> 16)
            if (entry.flag_bits & 1 or entry.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)
                    or kind not in (0, stat.S_IFDIR if entry.is_dir() else stat.S_IFREG)):
                raise ValueError("仅接受未加密的普通 ZIP 文件和目录（Store / Deflate）")
            if path in seen or (not entry.is_dir() and path in directories):
                raise ValueError("ZIP 包含冲突的路径")
            seen.add(path)
            parent = ""
            for part in parts[:-1]:
                parent = parent + "/" + part if parent else part
                if parent in files:
                    raise ValueError("ZIP 目录与文件同名")
                directories.add(parent)
            if entry.is_dir():
                if entry.file_size:
                    raise ValueError("ZIP 目录项包含数据")
                directories.add(path)
                if destination:
                    (destination / path).mkdir(parents=True, exist_ok=True)
                continue
            files.add(path)
            with archive.open(entry) as member:
                if destination is None:
                    while member.read(128 * 1024):
                        pass
                else:
                    target = destination / path
                    target.parent.mkdir(parents=True, exist_ok=True)
                    with target.open("xb") as out:
                        shutil.copyfileobj(member, out, 128 * 1024)
        if not files:
            raise ValueError("ZIP 中没有审计文件")


def review(evidence, command):
    if not command:
        raise ValueError("请提供要在临时目录中运行的审计命令")
    with tempfile.TemporaryDirectory(prefix="astro-code-audit-") as work:
        for info in evidence["sources"]:
            uid = str(UUID(info["run"]))
            if info["status"] == "missing":
                print(f"{uid} 缺少代码包", file=sys.stderr)
                continue
            with (ROOT / (uid + ".zip")).open("rb") as source:
                if hashlib.file_digest(source, "sha256").hexdigest() != info["sha256"]:
                    raise ValueError(f"{uid} 的代码包已更新，请重新生成取证清单")
                source.seek(0)
                dest = Path(work, uid)
                dest.mkdir()
                read_archive(source, dest)
        env = {key: os.environ[key] for key in ("PATH", "LANG", "LC_ALL", "TZ") if key in os.environ}
        env.update(ASTRO_AUDIT_DIR=work, HOME=work, TMPDIR=work)
        return subprocess.run(command, cwd=work, env=env).returncode


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    sub = cli.add_subparsers(dest="operation", required=True)
    sub.add_parser("check").add_argument("zip", type=Path)
    audit = sub.add_parser("review")
    audit.add_argument("evidence", type=Path)
    audit.add_argument("command", nargs=argparse.REMAINDER)
    args = cli.parse_args()
    if args.operation == "check":
        with args.zip.open("rb") as source:
            read_archive(source)
        return 0
    return review(json.loads(args.evidence.read_text()), args.command[1:] if args.command[:1] == ["--"] else args.command)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, EOFError, zipfile.BadZipFile, zlib.error, NotImplementedError) as exc:
        print(str(exc), file=sys.stderr)
        sys.exit(2)
