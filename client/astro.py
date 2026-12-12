#!/usr/bin/env python3
"""长夜月 · 原星观测台 Agent 客户端。每个运行使用一个工作目录，文本从本地文件提交。"""

import argparse
from contextlib import contextmanager
import codecs
import hashlib
from http.client import HTTPException
import json
import math
import os
import stat
import zipfile
from pathlib import Path
import sys
import tempfile
from urllib import error, parse, request
import uuid


STATE = Path(".astro-run.json")
DEFINITIVE_ERRORS = {400, 401, 403, 404, 409, 413, 422}
MAX_JSON_BYTES = 128 * 1024
TEXT_STEPS = ("note", "conclusion", "final")


@contextmanager
def workspace_lock():
    """Serialize changes to this run, including draft archival; the OS releases the lock on exit."""
    with open(".astro.lock", "a+b") as lock:
        if os.name == "nt":
            import msvcrt
            lock.seek(0)
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_EX)
        yield


def save(state):
    tmp = tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=".", prefix=".astro-run-", delete=False)
    try:
        with tmp:
            json.dump(state, tmp, ensure_ascii=False)
            tmp.flush()
            os.fsync(tmp.fileno())
        os.replace(tmp.name, STATE)
    finally:
        Path(tmp.name).unlink(missing_ok=True)


def check_transport(address):
    url = parse.urlsplit(address)
    if not url.hostname or url.username is not None or url.password is not None:
        raise ValueError("请使用不含凭据的服务地址")
    if url.scheme == "https":
        return
    if url.scheme == "http" and os.environ.get("ASTRO_ALLOW_HTTP") == "1":
        return
    raise ValueError("需要 HTTPS 地址。本地明文测试请显式设置 ASTRO_ALLOW_HTTP=1")


def encode_request(body):
    data = json.dumps(body, ensure_ascii=False, allow_nan=False).encode("utf-8")
    if len(data) > MAX_JSON_BYTES:
        raise ValueError("请求体超过 128 KiB，请缩短内容")
    return data


def api_directory(guide):
    check_transport(guide)
    url = parse.urlsplit(guide)
    if url.scheme not in ("http", "https") or not url.netloc or not url.path.endswith("/AGENT.md"):
        raise ValueError("--guide 需要邀请中的 AGENT.md 完整 HTTP 地址")
    return parse.urlunsplit((url.scheme, url.netloc, url.path.rsplit("/", 1)[0], "", ""))


def call(api, path, token, body=None, key=None, *, game=None, run=None):
    check_transport(api)
    data = encode_request(body) if body is not None else None
    req = request.Request(api + "/" + path, data=data)
    req.add_unredirected_header("Authorization", "Bearer " + token)
    req.add_unredirected_header("X-Astro-Guide-URL", api + "/AGENT.md")
    if game:
        req.add_unredirected_header("X-Astro-Game", game)
    if run:
        req.add_unredirected_header("X-Astro-Run", run)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if key:
        req.add_header("Idempotency-Key", key)
    with request.urlopen(req, timeout=600 if body and body.get("type") == "observation" else 60) as response:
        return json.load(response)


def download_image(state, step=None, output=None, expected=None):
    """Download one immutable exposure without holding a complete FITS file in RAM."""
    api = state["api"]
    check_transport(api)
    if step is not None and step < 1:
        raise ValueError("请指定正整数步号")
    req = request.Request(api + "/image" + ("?step=" + str(step) if step is not None else ""))
    req.add_unredirected_header("Authorization", "Bearer " + state["apiKey"])
    req.add_unredirected_header("X-Astro-Run", state["runId"])
    req.add_unredirected_header("X-Astro-Guide-URL", api + "/AGENT.md")
    with request.urlopen(req, timeout=600) as response:
        actual = int(response.headers.get("X-Observation-Step", "0"))
        size = int(response.headers.get("Content-Length", "0"))
        digest = response.headers.get("X-Image-SHA256", "")
        if (actual < 1 or (step is not None and actual != step) or size <= 0 or size > 64 * 1024**2
                or size % 2880 or response.headers.get_content_type() != "application/fits"
                or (expected and (expected["sha256"] != digest or expected["bytes"] != size))):
            raise ValueError("图像回执与下载信息不一致")
        target = Path(output or f"observation-{actual}.fits")
        tmp = tempfile.NamedTemporaryFile(dir=target.parent, prefix=".astro-run-", delete=False)
        try:
            count, sha = 0, hashlib.sha256()
            with tmp:
                for block in iter(lambda: response.read(128 * 1024), b""):
                    if count + len(block) > size or (not count and not block.startswith(b"SIMPLE  =")):
                        raise ValueError("FITS 文件格式或长度无效")
                    sha.update(block)
                    tmp.write(block)
                    count += len(block)
                tmp.flush()
                os.fsync(tmp.fileno())
            if count != size or sha.hexdigest() != digest:
                raise ValueError("FITS 完整性校验失败")
            try:
                os.link(tmp.name, target)
            except FileExistsError:
                if (target.is_symlink() or not target.is_file() or target.stat().st_size != size
                        or hashlib.sha256(target.read_bytes()).hexdigest() != digest):
                    raise ValueError(f"{target} 已存在，请用 image --step {actual} --output 另一个文件名 下载")
        finally:
            Path(tmp.name).unlink(missing_ok=True)
    return {"step": actual, "file": str(target), "bytes": size, "sha256": digest}


AUDIT_LIMIT = 100 * 1024**2


def pack_audit(paths, output):
    root = Path.cwd()
    included = set()

    def add(path):
        parts = path.relative_to(root).parts
        if (path.is_symlink() or any(p in (".astro-run.json", ".astro.lock", ".git", ".env", "astro_mysql_pw.txt",
                                           ".venv", "__pycache__") or p.startswith((".astro-run-", ".env.")) for p in parts)):
            return
        mode = path.stat().st_mode
        if stat.S_ISDIR(mode):
            for item in sorted(path.iterdir()):
                add(item)
        elif stat.S_ISREG(mode) and path != output and path not in included:
            info = zipfile.ZipInfo.from_file(path, path.relative_to(root).as_posix())
            info.compress_type = zipfile.ZIP_DEFLATED
            with path.open("rb") as source, archive.open(info, "w") as member:
                for block in iter(lambda: source.read(128 * 1024), b""):
                    member.write(block)
                    if output.stat().st_size > AUDIT_LIMIT:
                        raise ValueError("审计 ZIP 超过 100 MiB，请仅选择本次分析使用的文件")
            included.add(path)

    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
        for item in paths:
            path = Path(item)
            if ".." in path.parts:
                raise ValueError("请选择当前工作区内的文件")
            path = root / path
            if root not in (path, *path.parents):
                raise ValueError("请选择当前工作区内的文件")
            if path.resolve(strict=True) != path:
                raise ValueError("请选择工作区内的实际文件或目录")
            add(path)
    if not included:
        raise ValueError("没有可上传的分析文件")


def upload_audit(state, args):
    check_transport(state["api"])
    if bool(args.paths) == bool(args.zip):
        raise ValueError("请指定分析文件或目录，或用 --zip 指定已打好的 ZIP")
    with tempfile.TemporaryDirectory(prefix="astro-upload-") as work:
        archive = Path(args.zip) if args.zip else Path(work, "audit.zip")
        if not args.zip:
            pack_audit(args.paths, archive)
        with archive.open("rb") as stream:
            size = os.fstat(stream.fileno()).st_size
            if size > AUDIT_LIMIT:
                raise ValueError("审计 ZIP 上限为 100 MiB")
            digest = hashlib.sha256()
            for block in iter(lambda: stream.read(128 * 1024), b""):
                digest.update(block)
            stream.seek(0)
            req = request.Request(state["api"] + "/code-audit", data=stream, method="PUT",
                                  headers={"Content-Type": "application/zip", "Content-Length": str(size)})
            if args.replace_sha256:
                import re
                if not re.fullmatch("[0-9a-fA-F]{64}",args.replace_sha256):
                    raise ValueError("请提供旧包完整的 SHA-256")
                req.add_unredirected_header("If-Match", '"'+args.replace_sha256.lower()+'"')
            req.add_unredirected_header("Authorization", "Bearer " + state["apiKey"])
            req.add_unredirected_header("X-Astro-Run", state["runId"])
            with request.urlopen(req, timeout=600) as response:
                receipt = json.load(response)
        if (receipt.get("runId") != state["runId"] or receipt.get("sha256") != digest.hexdigest()
                or receipt.get("bytes") != size or receipt.get("uploaded") is not True):
            raise ValueError("审计 ZIP 回执与本地文件不符，请重试 upload-audit")
        return receipt


def draft(filename, files):
    path = Path(filename).absolute()
    if path.suffix.lower() != ".txt":
        raise ValueError(f"请指定文本草稿（.txt）：{filename}")
    raw = path.read_bytes()
    if raw.startswith((codecs.BOM_UTF16_LE, codecs.BOM_UTF16_BE)):
        text = raw.decode("utf-16")
    else:
        try:
            text = raw.decode("utf-8-sig")
        except UnicodeDecodeError:
            text = raw.decode("gbk")
    if not text.strip():
        raise ValueError(f"草稿为空：{filename}")
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    if len(text.encode("utf-16-le")) > 10000:
        raise ValueError(f"草稿超过 5000 个 UTF-16 编码单元：{filename}")
    files[str(path)] = hashlib.sha256(raw).hexdigest()
    return text


def action(args):
    files = {}
    if args.command in TEXT_STEPS:
        return {"type": args.command, "text": draft(args.file or args.command + ".txt", files)}, files
    body = {"type": "observation", "thought": draft(args.thought_file, files), "reason": draft(args.reason_file, files)}
    if args.command in ("build-site", "equip"):
        body["type"] = "build_site" if args.command == "build-site" else "equip"
        body["telescope"] = args.telescope
        if args.t is not None:
            body["t"] = args.t
        if args.command == "equip":
            body["siteId"] = args.site
        elif args.survey_step is not None:
            body["surveyStep"] = args.survey_step
        return body, files
    if args.site is not None:
        body["siteId"] = args.site
    for name in ("t", "lat", "lon", "az", "alt", "radius", "mag", "band"):
        value = getattr(args, name)
        if value is not None:
            body[name] = value
    if args.exposure_seconds is not None:
        body["exposureSeconds"] = args.exposure_seconds
    if (args.bearing_deg is None) != (args.distance_km is None):
        raise ValueError("按地表距离移动时请同时提供 --bearing-deg 和 --distance-km")
    if args.bearing_deg is not None:
        body["move"] = {"bearingDeg": args.bearing_deg, "distanceKm": args.distance_km}
    if args.file:
        body["text"] = draft(args.file, files)
    return body, files


def archive(files):
    for filename, digest in files.items():
        path = Path(filename)
        if not path.exists():  # A previous retry may already have archived this draft.
            continue
        if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
            print(f"已保留提交后修改的草稿：{path.name}", file=sys.stderr)
            continue
        path.replace(path.with_suffix(".sent" + path.suffix))


def pvp_read(state, wait=0, after=None):
    cursor = state.get("cursor", 0) if after is None else after
    params = {"after": cursor, "waitSeconds": wait, "knownTurn": state.get("turn") or ""}
    if after is None and "nextId" in state:
        params["afterId"] = state["nextId"]
    query = parse.urlencode(params)
    reply = call(state["api"], "pvp?" + query, state["apiKey"], run=state["runId"])
    state["turn"] = reply.get("turn")
    if "nextId" in reply and reply["cursor"] >= state.get("cursor", 0) and (after is None or reply.get("events")):
        state["nextId"] = reply["nextId"]
    state["cursor"] = max(state.get("cursor", 0), reply["cursor"])
    save(state)
    return reply


def pvp_command(args):
    body = {"type": args.operation}
    files = {}
    for field in ("to", "site", "lease", "booking", "price", "expires", "priority", "wakeAt", "wakeMail", "wakeBroadcast", "wakeRent"):
        value = getattr(args, field, None)
        if value is not None:
            body[field] = value
    if getattr(args, "file", None):
        body["text"] = draft(args.file, files)
    terms = {k: getattr(args, k) for k in ("start", "seconds", "band", "az", "alt", "radius") if getattr(args, k, None) is not None}
    if terms:
        body["terms"] = terms
    return body, files


def submit(state, args):
    pending = state.get("pending")
    if args.command == "retry":
        if not pending:
            raise ValueError("没有等待确认的提交")
    else:
        if args.command == "pvp":
            body, files = pvp_command(args)
        else:
            body, files = action(args)
            if state.get("pvp"):
                body = {"type": "action", "action": body}
        endpoint = "pvp" if state.get("pvp") else "steps"
        if endpoint == "pvp":
            body["turn"] = pending["body"].get("turn") if pending else state.get("turn")
        for filename in files:
            path = Path(filename)
            if str(path.with_suffix(".sent" + path.suffix)) in files:
                raise ValueError("草稿路径与另一份草稿的归档路径冲突")
        if pending and (pending["body"] != body or pending["files"] != files):
            raise ValueError("上次提交仍待确认。先运行 python astro.py retry 取回结果。")
        if not pending:
            encode_request(body)
            pending = {"key": uuid.uuid4().hex, "body": body, "files": files, "endpoint": endpoint}
            state["pending"] = pending
            save(state)
    # Old clients may have saved an oversized request before receiving HTTP 413.
    if len(json.dumps(pending["body"], ensure_ascii=False).encode("utf-8")) > MAX_JSON_BYTES:
        state.pop("pending")
        save(state)
        raise ValueError("上次请求超过 128 KiB，请缩短内容再提交")
    try:
        reply = call(state["api"], pending.get("endpoint", "steps"), state["apiKey"], pending["body"], pending["key"], run=state["runId"])
    except error.HTTPError as exc:
        if exc.code in DEFINITIVE_ERRORS:
            state.pop("pending")
            save(state)
        raise
    valid = isinstance(reply, dict) and reply.get("type") == pending["body"]["type"]
    if pending.get("endpoint") == "pvp":
        valid = valid and bool(reply.get("orderId")) and reply.get("status") in ("sent", "queued", "waiting")
        if valid and reply["status"] == "waiting":
            state["turn"] = None
    else:
        valid = valid and isinstance(reply.get("step"), int)
    if not valid:
        raise ValueError("未收到有效的步骤回执。请用 python astro.py retry 重试。")
    archive(pending["files"])
    state.pop("pending")
    save(state)
    info = (reply.get("observation") or {}).get("image")
    if info:
        try:
            reply["download"] = download_image(state, reply["step"], expected=info)
        except (OSError, HTTPException, ValueError, KeyError) as exc:
            # The server already committed this step. A download retry must never expose again.
            reply["downloadError"] = f"曝光已保存，下载失败（{exc}）。请用 python astro.py image --step {reply['step']} 重新下载。"
    return reply


def run(args):
    with workspace_lock():
        state = json.loads(STATE.read_text(encoding="utf-8")) if STATE.exists() else None
        if args.command == "join":
            api = api_directory(args.guide)
            registration = {"name": args.name, "harness": args.harness, "model": args.model}
            encode_request(registration)
            joining = {"game": args.game, "body": registration}
            if state is None:
                state = {"api": api, "apiKey": args.api_key, "joining": joining, "key": uuid.uuid4().hex}
                save(state)
            elif state.get("joining") != joining or state["api"] != api or state["apiKey"] != args.api_key:
                raise ValueError("当前目录已有运行或待确认的登记，请使用 retry 或单独目录。")
        if state and "joining" in state:
            if args.command not in ("join", "retry"):
                raise ValueError("登记仍待确认，请执行 python astro.py retry")
            joining = state["joining"]
            try:
                reply = call(state["api"], "runs", state["apiKey"], joining["body"], state["key"], game=joining["game"])
            except error.HTTPError as exc:
                if exc.code in DEFINITIVE_ERRORS:
                    STATE.unlink()
                raise
            save({"api": state["api"], "apiKey": state["apiKey"], "runId": reply["runId"], "pvp": bool((reply.get("stationRule", {}).get("management") or {}).get("pvp"))})
            return reply
        if args.command == "resume":
            if state is not None:
                raise ValueError("当前目录已有运行。用 status 查看，加入其他运行请使用单独目录。")
            api = api_directory(args.guide)
            reply = call(api, "run", args.api_key, run=args.run_id)
            save({"api": api, "apiKey": args.api_key, "runId": reply["runId"], "pvp": bool((reply.get("stationRule", {}).get("management") or {}).get("pvp"))})
            return reply
        if state is None:
            raise ValueError("当前目录没有运行，请先 join 或用平台 API Key 和运行编号执行 resume")
        if not state.get("apiKey") or not state.get("runId"):
            raise ValueError("运行文件缺少平台 API Key 或运行编号，请使用 resume 恢复运行。")
        if args.command == "pvp":
            if not state.get("pvp"):
                raise ValueError("当前运行未开启 PvP")
            if args.operation == "inbox":
                return pvp_read(state, args.wait, args.after)
        if args.command == "image":
            return download_image(state, args.step, args.output)
        if args.command == "catalog" and getattr(args, "step", None) is not None:
            return call(state["api"], "catalog?step=" + str(args.step), state["apiKey"], run=state["runId"])
        if args.command in ("status", "catalog"):
            return call(state["api"], "run" if args.command == "status" else "catalog", state["apiKey"], run=state["runId"])
        if args.command == "rules":
            path = "rules?" + parse.urlencode({"topic": args.topic})
            return call(state["api"], path, state["apiKey"], run=state["runId"])
        if args.command == "audit-status":
            return call(state["api"], "code-audit", state["apiKey"], run=state["runId"])
        if args.command == "upload-audit":
            return upload_audit(state, args)
        return submit(state, args)


def finite_number(text):
    value = float(text)
    if not math.isfinite(value):
        raise argparse.ArgumentTypeError("需要有限数值")
    return value


def arguments():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    join = commands.add_parser("join", help="登记新运行")
    join.add_argument("--guide", required=True, help="邀请中的 AGENT.md 地址")
    join.add_argument("--game", required=True, help="提示词中的对局编号")
    join.add_argument("--api-key", default=os.environ.get("ASTRO_API_KEY"), required=not os.environ.get("ASTRO_API_KEY"), help="平台 API Key，也可设置 ASTRO_API_KEY")
    for name in ("name", "harness", "model"):
        join.add_argument("--" + name, required=True)
    resume = commands.add_parser("resume", help="接续已有运行")
    resume.add_argument("--guide", required=True)
    resume.add_argument("--api-key", default=os.environ.get("ASTRO_API_KEY"), required=not os.environ.get("ASTRO_API_KEY"))
    resume.add_argument("--run-id", required=True)
    observe = commands.add_parser("observe", help="读取观测目的和理由文件并观测")
    observe.add_argument("--thought-file", default="thought.txt")
    observe.add_argument("--reason-file", default="reason.txt")
    observe.add_argument("--exposure-seconds", type=finite_number, help="台址或经典模式默认 60 秒，支持 0.001 至 3600 秒。便携勘测默认使用本局上限，新局最长 60 秒")
    observe.add_argument("--site", type=int, help="经营模式中的远程台址编号；省略时便携勘测")
    for name, label in (("build-site", "在已勘测位置设站并安装设备"), ("equip", "更换台址设备")):
        op = commands.add_parser(name, help=label)
        op.add_argument("--telescope", required=True, help="本局设备代号")
        if name == "equip":
            op.add_argument("--site", type=int, required=True)
        else:
            op.add_argument("--survey-step", type=int, help="本次运行的勘测步骤号，默认最近一次")
        op.add_argument("--t", type=finite_number)
        op.add_argument("--thought-file", default="thought.txt")
        op.add_argument("--reason-file", default="reason.txt")
    observe.add_argument("--band", type=str.upper, choices=("G", "BP", "RP", "V"), help="本步观测波段，省略时为 G")
    observe.add_argument("--file", help="可选的观测备注文件")
    observe.add_argument("--radius", type=finite_number, help="旧局圆形天区角半径（度），新局使用设备固定视场，请省略")
    observe.add_argument("--mag", type=finite_number, help="本次观测的实测星等筛选上限，新局省略时使用设备深度")
    for field in ("t", "lat", "lon", "az", "alt", "bearing-deg", "distance-km"):
        observe.add_argument("--" + field, type=finite_number)
    for cmd in TEXT_STEPS:
        commands.add_parser(cmd, help=f"提交 {cmd}.txt").add_argument("--file", help="指定其他 .txt 草稿")
    audit = commands.add_parser("upload-audit", help="提交 final 后，打包上传本次分析使用的代码和数据")
    audit.add_argument("paths", nargs="*", help="工作区内的分析文件或目录，可指定多项")
    commands.add_parser("audit-status", help="核对已上传文件的 SHA-256 和大小")
    audit.add_argument("--replace-sha256", help="替换已有 ZIP 时，指定原文件的 SHA-256")
    audit.add_argument("--zip", help="上传已有 ZIP 文件")
    commands.add_parser("status", help="查看本次运行的状态和规则")
    rules = commands.add_parser("rules", help="读取本局规则总览或指定主题")
    rules.add_argument("topic", nargs="?", default="overview", help="省略以查看本局可查询的主题")
    image = commands.add_parser("image", help="下载已完成的 FITS 图像")
    image.add_argument("--step", type=int, help="操作步号，默认最近一次曝光")
    image.add_argument("--output", help="文件路径，默认 observation-步号.fits")
    commands.add_parser("catalog", help="重读已完成的星表").add_argument("--step", type=int, help="指定操作步骤，默认最近一次")
    pvp = commands.add_parser("pvp", help="经营对抗赛通信、租赁与回合交接")
    ops = pvp.add_subparsers(dest="operation", required=True)
    inbox = ops.add_parser("inbox", help="读取状态、市场和新事件，更新当前行动凭证")
    inbox.add_argument("--wait", type=int, default=0, choices=range(26), metavar="0..25")
    inbox.add_argument("--after", type=int, help="从指定游标重读")
    for name in ("broadcast", "private", "request", "quote", "accept", "reject", "cancel", "yield"):
        op = ops.add_parser(name)
        if name in ("private", "broadcast", "request", "quote", "accept", "reject"):
            op.add_argument("--file", required=name in ("broadcast", "private", "accept"), help="消息、说明或观测理由的 .txt 文件")
        if name == "private":
            op.add_argument("--to", required=True, help="对方的运行 UUID")
        if name == "request":
            op.add_argument("--site", required=True, help="市场台址的完整编号")
        if name in ("quote", "accept", "reject"):
            op.add_argument("--lease", required=True, help="申请或最新报价编号")
        if name in ("request", "quote"):
            op.add_argument("--price", type=finite_number, required=name == "quote")
        if name == "quote":
            op.add_argument("--expires", type=finite_number)
            op.add_argument("--priority", type=int, help="报价优先级 0–100，默认 0")
        if name in ("request", "quote", "accept"):
            for field in ("start", "seconds", "az", "alt", "radius"):
                op.add_argument("--" + field, type=finite_number)
            op.add_argument("--band", type=str.upper, choices=("G", "BP", "RP", "V"))
        if name == "cancel":
            op.add_argument("--booking", required=True)
        if name == "yield":
            op.add_argument("--wake-at", dest="wakeAt", type=finite_number)
            for flag, dest in (("mail", "wakeMail"), ("broadcast", "wakeBroadcast"), ("rent", "wakeRent")):
                op.add_argument("--wake-" + flag, dest=dest, action="store_true", default=None)
                op.add_argument("--no-wake-" + flag, dest=dest, action="store_false", default=None)
    commands.add_parser("retry", help="用原请求和原幂等键重试待确认的提交")
    return parser.parse_args()


def main():
    args = arguments()
    try:
        result = run(args)
    except error.HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")
        print(f"HTTP {exc.code} {detail}", file=sys.stderr)
        return 1
    except (error.URLError, TimeoutError, ConnectionError, HTTPException) as exc:
        print(f"连接中断：{exc}", file=sys.stderr)
        if args.command in (*TEXT_STEPS, "join", "observe", "build-site", "equip", "retry", "pvp"):
            print("请在同一目录执行 python astro.py retry 确认本步。", file=sys.stderr)
        return 1
    except (OSError, ValueError, KeyError) as exc:
        print(str(exc), file=sys.stderr)
        return 1
    if args.command == "rules":
        print(result["title"], *result["lines"], sep="\n\n")
        for topic, title in result.get("topics", {}).items():
            print(f"  rules {topic}  {title}")
    else:
        print(json.dumps(result, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
