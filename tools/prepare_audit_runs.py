#!/usr/bin/env python3
"""Select an ordered same-game cohort. Export private review evidence, not server credentials."""
from decimal import Decimal
import argparse
import gzip
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from urllib.parse import parse_qs, urlsplit
from uuid import UUID


def run_id(value):
    if "://" in value:
        values = parse_qs(urlsplit(value).query).get("run", [])
        if len(values) != 1:
            raise ValueError("复盘地址须包含一个 run 参数")
        value = values[0]
    return str(UUID(value))


def db_reader(project):
    env = {k:v for k,v in os.environ.items() if k in (
        "PATH","HOME","LANG","LC_ALL","ASTRO_DB_URL","ASTRO_DB_USER","ASTRO_DB_PASSWORD_FILE",
        "ASTRO_DB_PASSWORD","MYSQL_PWD")}
    url = urlsplit(env.get("ASTRO_DB_URL", "jdbc:mysql://127.0.0.1:3306/astro_gaia").removeprefix("jdbc:"))
    if url.scheme != "mysql" or not url.hostname or not url.path.strip("/"):
        raise ValueError("ASTRO_DB_URL 需要指定 MySQL 主机和库名")
    private_path = Path.home() / ".config/astro-observatory/database-password"
    password_path = Path(env.get("ASTRO_DB_PASSWORD_FILE", private_path if private_path.exists()
                                 else project / "astro_mysql_pw.txt")).expanduser()
    if env.get("ASTRO_DB_PASSWORD"):
        env["MYSQL_PWD"] = env["ASTRO_DB_PASSWORD"]
    elif "MYSQL_PWD" not in env and password_path.is_file():
        with os.fdopen(os.open(password_path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))) as credential:
            if os.name == "posix" and os.fstat(credential.fileno()).st_mode & 0o077:
                raise ValueError("请将数据库口令文件权限设为 0600")
            env["MYSQL_PWD"] = credential.read().rstrip()
    cmd = ["mysql", "--default-character-set=utf8mb4", "--batch", "--raw", "--skip-column-names",
           "--host", url.hostname, "--port", str(url.port or 3306), "--user", env.get("ASTRO_DB_USER", "astro"),
           "--database", url.path.strip("/")]

    for key in list(env):
        if key.startswith("ASTRO_"):
            env.pop(key)

    def read(sql):
        result = subprocess.run(cmd, input="START TRANSACTION READ ONLY;\n" + sql + ";\nCOMMIT;\n",
                                env=env, text=True, stdout=subprocess.PIPE, check=True)
        return result.stdout.splitlines()
    return read


def audit_root(project):
    return Path(os.environ.get("ASTRO_CODE_AUDIT_ROOT", project / "code_audit")).resolve()


def code_info(root, uid):
    source = root / (uid + ".zip")
    try:
        with source.open("rb") as f:
            return {"run": uid, "status": "available", "bytes": os.fstat(f.fileno()).st_size,
                    "sha256": hashlib.file_digest(f, "sha256").hexdigest()}
    except FileNotFoundError:
        return {"run": uid, "status": "missing"}


def select(args, read):
    game = str(UUID(args.game)) if args.game else None
    wanted = [run_id(x) for x in args.runs] if args.runs else args.models
    if len(wanted) < 2 or len(wanted) != len(set(wanted)):
        raise ValueError("请指定至少两条不同的运行或模型")
    if args.models and not game:
        raise ValueError("用模型名选择时请同时提供 --game，或改用完整 run ID")
    if args.runs:
        clause = 'r.id IN (' + ','.join(f"'{uid}'" for uid in wanted) + ')'
    else:
        clause = f"g.id='{game}'"
    raw = read(f"""SELECT HEX(JSON_OBJECT('run',r.id,'game',g.id,'agent',r.agent_name,
        'model',i.model,'harness',i.harness,'finished',r.finished,'steps',r.step_count,
        'exposureSeconds',m.totalExposureSeconds,'spanSeconds',m.elapsedObservationSeconds,
        'logEnd',(SELECT COALESCE(MAX(l.id),0) FROM observatory_pvp_log l WHERE l.game_id=g.id),
        'reserved',COALESCE((SELECT SUM(b.cost+b.rent)
           FROM JSON_TABLE(p.state,'$.bookings[*]' COLUMNS(
               actor CHAR(36) PATH '$.actor',cost DECIMAL(32,2) PATH '$.plan.charge.cost',
               rent DECIMAL(32,2) PATH '$.rent')) b WHERE b.actor=r.id),0)))
        FROM observatory_run r JOIN observatory_game g USING(owner_hash)
        LEFT JOIN observatory_pvp p ON p.game_id=g.id
        LEFT JOIN observatory_run_identity i ON i.run_id=r.id
        LEFT JOIN observatory_exposure_metric m ON m.run_id=r.id WHERE {clause}""")
    candidates = [json.loads(bytes.fromhex(row)) for row in raw]
    cohort = []
    for requested in wanted:
        rows = [r for r in candidates if r["run" if args.runs else "model"] == requested]
        if len(rows) != 1:
            choices = ", ".join(r["run"] for r in rows)
            raise ValueError(f"{requested!r} 匹配 {len(rows)} 条；请核对选择或指定 run ID。{choices}")
        cohort.append(rows[0])
    games = {r["game"] for r in cohort}
    if len(games) != 1 or (game and games != {game}):
        raise ValueError("运行不属于同一指定对局：" + ", ".join(r["run"] + " → " + r["game"] for r in cohort))
    return cohort


def business_summary(events, config, *, run=None, payments=(), reserved=0):
    """Use accepted charges and [start, end) bookings within this run's evidence snapshot."""
    costs = {name: Decimal(0) for name in ("survey", "build_site", "equip", "exposure", "rented_exposure")}
    sites, surveys, changes, boundaries = {}, {}, [], []
    income = sum((Decimal(str(p["rent"])) for p in payments if p["owner"] == run), Decimal(0))
    rentals = {p["step"]: p for p in payments if p["tenant"] == run}
    rent_paid = Decimal(0)
    rented = []
    exposures = 0
    for entry in events:
        e = entry["event"]
        c = e.get("charge")
        if not c:
            continue
        kind, step = c["activity"], entry["step"]
        costs[kind] += Decimal(str(c["cost"]))
        if kind == "survey":
            surveys[step] = {"step":step, "lat":e["lat"], "lon":e["lon"], "seeingArcsec":e.get("seeingArcsec")}
        elif kind == "build_site":
            sites[c["siteId"]] = {"siteId":c["siteId"], "builtAt":step, "surveyStep":c.get("surveyStep"),
                                   "lat":e["lat"], "lon":e["lon"], "telescope":c["telescope"], "exposures":0}
        elif kind == "equip":
            site = sites[c["siteId"]]
            changes.append({"step":step,"siteId":c["siteId"],"from":site["telescope"],"to":c["telescope"]})
            site["telescope"] = c["telescope"]
        elif kind in ("exposure", "rented_exposure"):
            start = Decimal(str(e["t"]))
            end = start + Decimal(str(e["exposureSeconds"]))
            boundaries.extend(((start, 1), (end, -1)))
            if kind == "rented_exposure":
                payment = rentals.get(step)
                if not payment:
                    raise ValueError(f"第 {step} 步租入曝光缺少结算记录")
                rent = Decimal(str(payment["rent"]))
                rent_paid += rent
                rented.append({"step": step, "owner": payment["owner"], "siteId": c["siteId"],
                               "rent": str(rent), "instrumentCost": str(Decimal(str(c["cost"])) - rent)})
            else:
                sites[c["siteId"]]["exposures"] += 1
            exposures += 1
    active = peak = 0
    parallel = previous = Decimal(0)
    for instant, delta in sorted(boundaries):
        if active >= 2:
            parallel += instant - previous
        active += delta
        peak = max(peak, active)
        previous = instant
    spent = sum(costs.values())
    limited = config.get("fundingMode", "finite") == "finite"
    balance = Decimal(str(config["budget"])) + income - spent if limited else None
    reserved = Decimal(str(reserved))
    return {"fundingMode":"finite" if limited else "unlimited", "totalSpent":str(spent),
            "balance":str(balance) if limited else None, "reserved":str(reserved),
            "available":str(balance - reserved) if limited else None,
            "rentPaid":str(rent_paid), "rentIncome":str(income), "rentedExposures":rented,
            "instrumentAndFacilityCost":str(spent-rent_paid),
            "costByActivity":{k:str(v) for k,v in costs.items()}, "surveyCount":len(surveys),
            "exposureCount":exposures, "peakParallelSites":peak, "parallelSeconds":str(parallel),
            "surveys":list(surveys.values()), "sites":list(sites.values()), "equipmentChanges":changes}


def collect(args):
    read = db_reader(args.project)
    cohort = select(args, read)
    sources = [code_info(audit_root(args.project), row["run"]) for row in cohort]
    game = cohort[0]['game']
    by_run = {r['run']: r for r in cohort}
    # Bound event history to the step count seen during selection, including for live runs.
    for uid, r in by_run.items():
        raw = read(f"""SELECT HEX(JSON_OBJECT('step',step_no,'kind',kind,
            'event',JSON_REMOVE(event,'$.sourceIp'))) FROM observatory_step
            WHERE run_id='{uid}' AND step_no<={int(r['steps'])} ORDER BY step_no""")
        r["events"] = [json.loads(bytes.fromhex(line)) for line in raw]
        if len(r["events"]) != r["steps"]:
            raise ValueError(f"{uid} 事件数与运行摘要不符，请重新核对")
    raw = read(f"""SELECT HEX(JSON_REMOVE(w.settings,'$.salt')) FROM observatory_world w
                   JOIN observatory_game g USING(owner_hash) WHERE g.id='{game}'""")
    if len(raw) != 1:
        raise ValueError("找不到该局唯一的世界设置")
    world = json.loads(bytes.fromhex(raw[0]))
    management = (world.get("stationRule") or {}).get("management")
    payments = []
    if management and management.get("pvp"):
        # A payment and its observation share an order ID and commit in the same transaction.
        last = int(cohort[0]["logEnd"])
        rows = read(f"""SELECT HEX(event) FROM observatory_pvp_log
                       WHERE game_id='{game}' AND id<={last} AND event->>'$.type' IN ('paid','catalog','image')
                       ORDER BY id""")
        paid = {}
        for line in rows:
            event = json.loads(bytes.fromhex(line), parse_float=Decimal)
            order = event["orderId"]
            if event["type"] == "paid":
                paid[order] = event
            elif order in paid:
                payment = paid.pop(order)
                payments.append({"tenant":payment["sender"], "owner":payment["recipient"],
                                 "rent":payment["data"]["rent"], "step":event["data"]["step"]})
        if paid:
            raise ValueError("存在未匹配到观测结果的租金记录")
    for row in cohort:
        row.pop("logEnd")
        reserved = row.pop("reserved")
        if management:
            row["operations"] = business_summary(row["events"], management, run=row["run"],
                                                 payments=payments, reserved=reserved)
    frames = []
    for ref in args.frame:
        source, number = ref.rsplit(":", 1)
        uid, step = run_id(source), int(number)
        if uid not in by_run or not 1 <= step <= by_run[uid]["steps"]:
            raise ValueError(f"帧不属于所选运行及步数范围：{ref}")
        rows = read(f"SELECT HEX(response), HEX(sky) FROM observatory_step WHERE run_id='{uid}' AND step_no={step} AND kind='observation'")
        if len(rows) != 1:
            raise ValueError(f"步骤不是一帧已保存的观测：{ref}")
        values = rows[0].split("\t")
        def unpack(field):
            return None if field == "NULL" else json.loads(gzip.decompress(bytes.fromhex(field)))
        frames.append({"run": uid, "step": step, "response": unpack(values[0]), "sky": unpack(values[1])})
    return {"schemaVersion": 2, "game": game, "sources": sources, "runs": cohort, "world": world,
            "frames": frames}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    group = p.add_mutually_exclusive_group(required=True)
    group.add_argument("--runs", nargs="+", help="完整 run UUID 或 archives?run=... 链接，保留顺序")
    group.add_argument("--models", nargs="+", help="局内唯一的数据库登记模型名，搭配 --game")
    p.add_argument("--game", help="对局 UUID")
    p.add_argument("--project", type=Path, default=Path.cwd(), help="观测台仓库，供查找本地数据库配置")
    p.add_argument("--frame", action="append", default=[], metavar="RUN:STEP", help="额外取一帧原始观测及当步真实星名映射，可重复")
    p.add_argument("--out", type=Path, default=Path("comparison-evidence.json"))
    args = p.parse_args()
    evidence = collect(args)
    target = args.out.expanduser()
    if target.resolve().is_relative_to(audit_root(args.project)):
        raise ValueError("输出不能覆盖输入代码")
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=target.parent, mode="w", encoding="utf-8", delete=False) as f:
        tmp = Path(f.name)
        try:
            json.dump(evidence, f, ensure_ascii=False, indent=2, allow_nan=False)
            f.close()
            tmp.replace(target)
        finally:
            tmp.unlink(missing_ok=True)
    print(f"同局 {evidence['game']}，已取 {len(evidence['runs'])} 条运行 → {target}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        sys.exit(str(exc))
