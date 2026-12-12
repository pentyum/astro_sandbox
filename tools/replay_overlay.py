"""Draw the sky, captions, and instrument and site panels."""

import base64
import math
from PIL import Image, ImageDraw, ImageOps
from functools import lru_cache
from io import BytesIO
from pathlib import Path
from replay_seeing import seeing_panel
from replay_storyboard import TYPES, field, fmt, numeric, telescope_catalogue, telescope_number
from replay_style import BLACK, MUTED, PAPER, RULE, SIGNAL, SIZE, PANEL as SURFACE, WHITE, fitted, font, write


MAP = (790, 466)
ORIGIN = (32, 147)
CENTER = (MAP[0] / 2, MAP[1] / 2)


def sky_image(canvas, sky, camera, focus, opening=False, previous=None, amount=1.0):
    im, target_label = canvas.frame(sky, camera, previous.sky if previous else None, amount,
                                   focus.name if focus and amount == 1 else None)
    if amount == 0 and previous:
        sky, opening = previous.sky, previous.kind == "opening"
    if not sky:
        write(ImageDraw.Draw(im), CENTER[0], round(CENTER[1])+8,
              "长夜月 / 原星观测台" if opening else "尚无观测星表", 23, MUTED, align="center")
    opacity = 1.0
    if previous and amount < 1 and (previous.focus or focus):
        focus_xy = canvas.moving_marker(camera, previous.sky, sky, previous.focus, focus, amount)
        if previous.focus is None:
            opacity = amount
        elif focus is None:
            opacity = 1 - amount
    else:
        focus_xy = canvas.project(camera, focus) if focus else None
    if focus_xy:
        background = im.copy() if opacity < 1 else None
        draw = ImageDraw.Draw(im)
        x, y = focus_xy[:2]
        draw.ellipse((x - 13, y - 13, x + 13, y + 13), outline=SIGNAL, width=2)
        for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            draw.line(
                (x + dx * 15, y + dy * 15, x + dx * 23, y + dy * 23), fill=SIGNAL, width=2
            )
        if amount == 1:
            text = (f"#{focus.number} " if focus.number else "") + target_label
            face = font(17, "bold")
            # The catalog abbreviation and observation number must both stay readable.
            if target_label == focus.name:
                text = fitted(text, face, 205)
            width = math.ceil(face.getlength(text)) + 16
            label_x = round(x + 23 if x + 23 + width <= MAP[0] - 4 else x - 23 - width)
            label_x = max(2, min(MAP[0]-width-2, label_x))
            top = max(2, min(MAP[1]-28, round(y)-13))
            draw.rectangle((label_x, top, label_x+width, top+25), fill=SIGNAL)
            write(draw, label_x+8, top+19, text, 17, BLACK, "bold")
        if background is not None:
            im = Image.blend(background, im, opacity)
    return im


def observation_time(seconds):
    value = numeric(seconds)
    if value is None:
        return "—"
    sign = "−" if value < 0 else ""
    if 0 < abs(value) < .001:
        return sign + "不足 1 毫秒"
    millis = math.floor(abs(value) * 1000 + .5)
    if 0 < millis < 1000:
        return f"{sign}{millis} 毫秒"
    days, rest = divmod(millis, 86400000)
    hours, rest = divmod(rest, 3600000)
    minutes, rest = divmod(rest, 60000)
    parts = [f"{n} {label}" for n, label in [(days, "天"), (hours, "小时"), (minutes, "分钟")] if n]
    if rest or not parts:
        parts.append(f"{format(rest / 1000, '.3f').rstrip('0').rstrip('.')} 秒")
    return sign + " ".join(parts)


def schedule_time(seconds):
    value = numeric(seconds)
    if value is None:
        return "—"
    whole = int(value)
    hours, rest = divmod(abs(whole), 3600)
    minutes, seconds = divmod(rest, 60)
    sign = "−" if whole < 0 else ""
    return f"{sign}{hours:02d}:{minutes:02d}:{seconds:02d}"


def exposure_caption(page):
    return "累计曝光  " + observation_time(page.exposure_ms / 1000)


ICON_DIR = Path(__file__).resolve().parents[1] / "src/main/resources/static/vendor/model-icons"


@lru_cache(maxsize=64)
def model_icon(family, model, player_number=None):
    key = "zai" if family == "glm" else family
    badge = Image.new("RGBA", (48, 48))
    draw = ImageDraw.Draw(badge)
    draw.rectangle((0, 0, 47, 47), fill=SURFACE)
    if key and key.isascii() and key.isalpha() and (ICON_DIR / (key + ".png")).is_file():
        with Image.open(ICON_DIR / (key + ".png")) as image:
            logo = image.convert("RGBA").resize((38, 38), Image.Resampling.LANCZOS)
        badge.alpha_composite(logo, (5, 5))
    else:
        initials = "".join(c for c in model.split("/")[-1] if c.isalnum())[:2].upper() or "?"
        write(draw, 24, 30, initials, 19, WHITE, "bold", align="center")
    if player_number is not None:
        label = str(player_number)
        face = font(15,"bold")
        width = max(18, math.ceil(face.getlength(label)) + 7)
        left = max(0,48-width)
        draw.rounded_rectangle((left,28,47,47),radius=4,fill=SIGNAL,outline=BLACK,width=1)
        write(draw,(left+47)/2,43,label,15,BLACK,"bold",align="center")
    return badge


PANEL = (842, 100, 406, 541)


def portrait_layer(encoded):
    if not encoded:
        return None
    _, _, width, height = PANEL
    with Image.open(BytesIO(base64.b64decode(encoded, validate=True))) as source:
        if source.width * source.height > 20_000_000:
            raise ValueError("模型立绘超过 2000 万像素")
        cropped = source.convert("RGBA").crop((0, 0, source.width, max(1, round(source.height * .75))))
    art = ImageOps.contain(cropped, (round(width * .70), height), Image.Resampling.LANCZOS)
    layer = Image.new("RGBA", (width,height))
    layer.paste(art, (width-art.width, height-art.height))
    layer.putalpha(layer.getchannel("A").point(lambda alpha: round(alpha * .30)))
    return layer


@lru_cache(maxsize=1)
def observatory_mark():
    # A monochrome crescent and a single star for the observatory masthead.
    mark = Image.new("RGBA", (192, 192))
    draw = ImageDraw.Draw(mark)
    draw.ellipse((5, 19, 161, 177), fill=WHITE)
    draw.ellipse((43, -7, 175, 145), fill=(0, 0, 0, 0))
    draw.polygon([(145, 12), (152, 38), (177, 45), (152, 52),
                  (145, 78), (138, 52), (113, 45), (138, 38)], fill=WHITE)
    return mark.resize((48, 48), Image.Resampling.LANCZOS)


def version_string(job, key):
    version = field(job, key)
    return ("v" + version if version[:1].isdigit() else version) or "未记录"


def fit_field(draw, x, baseline, value, width, size, *, keep_suffix=False):
    """Leave room for the end of model identifiers and keep dense telemetry legible."""
    value = " ".join(value.split())
    while size > 15 and font(size).getlength(value) > width:
        size -= 1
    face = font(size)
    if keep_suffix and face.getlength(value) > width:
        suffix = value[-10:]
        value = fitted(value[:-10], face, width-face.getlength(suffix)) + suffix
    write(draw, x, baseline, value, size, width=width)


GLOBE_SIZE = 204
GLOBE_ORIGIN = (602, 157)
ACTIVITIES = {"rented_exposure":"租入曝光","survey":"便携勘测", "exposure":"台址曝光", "build_site":"建立台址", "equip":"更换设备",
              "opening":"开局", "movement":"观测站移动", **{k:v for k,v in TYPES.items() if k not in ("build_site","equip")}}


def business_panel(im, sky_canvas, film, moment, page, rule):
    draw = ImageDraw.Draw(im)
    draw.rectangle((32,147,821,640),fill=SURFACE)
    im.paste(sky_canvas.resize((550,324),Image.Resampling.LANCZOS),(32,155))
    draw.line((590,151,590,480),fill=RULE)
    count_sites = sum(s["builtAt"] <= moment["step"] for s in film["sites"])
    write(draw,610,390,"观测站位置" if film.get("classic") else "台址分布",22,WHITE,"bold")
    position = f"{fmt(moment.get('lat'),2)}° / {fmt(moment.get('lon'),2)}°"
    write(draw,610,418,position if film.get("classic") else f"已建 {count_sites} 座",17,MUTED)
    write(draw,610,445,"金线 / 照度昼夜分界" if rule.get("daylightThreshold") is not None else "金线 / 几何晨昏线",14,MUTED)
    write(draw,610,470,"黄点 / 本步　空心 / 背面" if film.get("classic") else "菱形 / 玩家　圆点 / 台址",14,MUTED)
    draw.line((44,492,810,492),fill=RULE)
    action = ACTIVITIES.get(moment["activity"],"记录")
    if moment.get("siteId") or moment.get("pointLabel"):
        station=next((s for s in film["sites"] if s["id"]==moment.get("siteId")),{})
        label=station.get("label") or moment.get("pointLabel") or f"#{moment['siteId']}"
        action += f"　{label}　{moment['instrument']}"
    fit_field(draw,46,547,action,545,27)
    if moment["activity"] == "opening":
        movement = {"surface":"按方位和地表距离移动", "coordinates":"按经纬度移动", "fixed":"固定站点"}
        notes = [movement.get(rule.get("movementMode")), "起点经纬度公开" if rule.get("revealStartCoordinates") else "起点经纬度隐藏",
                 "时间只可持平或前进" if rule.get("timeForwardOnly") else "可调整观测时间"]
        write(draw,46,600,"　·　".join(filter(None,notes)),16,MUTED,width=750)
    elif moment["activity"] in ("survey","exposure","observation","rented_exposure") and page.sky:
        sky=page.sky
        label, value = sky.field_extent
        if "fieldWidthDeg" not in sky.meta:
            label = "视场半径"
        write(draw,46,600,f"{field(sky.meta,'band')} 波段　 方位 {fmt(sky.az)}°　高度 {fmt(sky.alt)}°　{label} {fmt(value)}°",16,MUTED,width=540)
    if moment["step"] and moment.get("seeing") is not None:
        write(draw,610,545,"台址视宁度",16,MUTED)
        fit_field(draw,610,600,f"{moment['seeing']:.3g}″",180,24)


def sky_panel(im, draw, page, job, sky_canvas):
    x0,y0 = ORIGIN
    _,sy,_,height = PANEL
    bottom = sy + height
    # Instrument viewport. Place readouts in the rails outside the sky projection.
    draw.rectangle((x0, sy, x0+MAP[0]-1, y0-1), fill=SURFACE)
    write(draw, x0+14, sy+28, "// SKY", 13, MUTED, "label")
    title = field(job, "worldTitle") or "观测天球"
    station = field(job, "stationName")
    sky_title = title if not station or station == title else title + " / " + station
    if page.focus:
        frame = f"引用第 {page.focus.step} 步 #{page.focus.number}"
    elif page.journey:
        frame = "观测站移动"
    elif page.sky and page.sky.step == 0:
        frame = "起始站点"
    elif page.sky:
        frame = f"第 {page.sky.step} 步天球"
    else:
        frame = "等待观测"
    frame = fitted(frame, font(15), 236)
    frame_width = font(15).getlength(frame)
    write(draw, x0+88, sy+30, sky_title, 21, WHITE, "bold", width=MAP[0]-117-frame_width)
    write(draw, x0+MAP[0]-14, sy+29, frame, 15, MUTED, align="right")
    im.paste(sky_canvas, ORIGIN)
    rail = y0 + MAP[1]
    draw.rectangle((x0, rail, x0+MAP[0]-1, bottom-1), fill=SURFACE)
    draw.line((x0, rail, x0+MAP[0]-1, rail), fill=RULE)
    if page.sky and not page.sky.meta.get("stationView"):
        band = field(page.sky.meta, "band")
        if band:
            write(draw, x0+560, rail+20, "波段", 14, MUTED)
            write(draw, x0+609, rail+20, band, 16)
        for n, (label, value) in enumerate((("方位角",page.sky.az), ("高度角",page.sky.alt), page.sky.field_extent)):
            x = x0+14+n*182
            write(draw, x, rail+20, label, 14, MUTED)
            write(draw, x+67, rail+20, fmt(value,2)+"°", 16)
    elif page.sky:
        write(draw, x0+14, rail+20, "地平坐标系", 14, MUTED)


TELESCOPES_PER_SCREEN = 5


def telescope_panel(draw, scopes, active):
    left, right, top = ORIGIN[0], ORIGIN[0]+MAP[0], PANEL[1]
    bottom = top+PANEL[3]
    draw.rectangle((left,top,right-1,bottom-1),fill=SURFACE)
    first = active // TELESCOPES_PER_SCREEN * TELESCOPES_PER_SCREEN
    stop = min(first+TELESCOPES_PER_SCREEN,len(scopes))
    write(draw,left+18,top+44,"本局望远镜",30,WHITE,"bold")
    write(draw,right-18,top+41,f"{active+1:02d} / {len(scopes):02d}",20,MUTED,"label",align="right")
    # Column ends are shared by the headers and right-aligned numeric values.
    columns = ((418,"口径 / mm","apertureMm"),(538,"视场 / °","field"),
               (665,"购置经费","price"),(802,"经费 / 秒","perSecond"))
    write(draw,left+20,top+92,"设备名称 / 代号",16,MUTED)
    for x,title,_ in columns:
        write(draw,x,top+92,title,16,MUTED,align="right")
    draw.line((left+14,top+105,right-14,top+105), fill=RULE)
    for i in range(first,stop):
        scope=scopes[i]
        y=top+112+(i-first)*76
        if i==active:
            draw.rectangle((left+8,y,right-8,y+72),fill="#35382a")
            draw.rectangle((left+8,y,left+12,y+72),fill=SIGNAL)
        ink=SIGNAL if i==active else WHITE
        write(draw,left+22,y+32," ".join(scope["name"].split()),23,ink,"bold",width=247)
        portable = "surveyMaxSeconds" in scope
        detail = "开局自带 · G 波段" if portable else scope["id"]
        write(draw,left+23,y+55,detail,15,MUTED,width=247)
        for x,_,key in columns:
            if key=="field":
                value=("边长 "+telescope_number(scope["fieldWidthDeg"]) if "fieldWidthDeg" in scope
                       else "半径 "+telescope_number(scope["fieldRadiusDeg"]))
            else:
                value=telescope_number(scope[key])
            size=22 if font(22).getlength(value)<=108 else 16
            write(draw,x,y+45,value,size,ink,width=112,align="right")
        draw.line((left+15,y+75,right-15,y+75),fill=RULE)
    current = scopes[active]
    if "surveyMaxSeconds" in current:
        limit = telescope_number(current["surveyMaxSeconds"])
        noise = telescope_number(current["surveyNoiseFactor"])
        extent = "固定方形视场" if "fieldWidthDeg" in current else "视场列为最大查询半径"
        note = f"便携勘测  ·  单次曝光上限 {limit} 秒  ·  误差倍率 {noise} 倍  ·  {extent}"
    else:
        note = "建站另计台址费，换机按新设备的购置价计费。"
    write(draw,left+18,bottom-16,note,15,MUTED)


def exposure_readings(draw, page, job, left, right):
    sky = page.sky
    row = page.image_row
    actor = (job.get("participants") or {}).get(page.actor, job)
    name = field(actor, "agentName") or "观测者"
    if row.get("runStep"):
        name = f"玩家 {actor['playerNumber']}  /  个人第 {row['runStep']} 步  /  {name}"
    write(draw, left, 207, name, 20, MUTED, width=right-left)
    values = [("波段", row["band"]), ("曝光时间", telescope_number(row["exposureSeconds"])+" s"),
              ("中心方位角", fmt(sky.az, 2)+"°"), ("中心高度角", fmt(sky.alt, 2)+"°"),
              ("视场边长", telescope_number(row["fieldWidthDeg"])+"°"),
              ("饱和像素", f"{row['image']['saturatedPixels']:,}")]
    for i, (label, value) in enumerate(values):
        x, y = left+248*(i%2), 258+81*(i//2)
        write(draw, x, y, label, 16, MUTED)
        write(draw, x, y+37, value, 30, SIGNAL if i < 2 else WHITE, "bold")


def exposure_panel(page, job, steps, serial, total):
    """Keep the entire detector square clear of labels, captions and sky annotations."""
    im = Image.new("RGB", SIZE, PAPER)
    draw = ImageDraw.Draw(im)
    row = page.image_row
    info = row["image"]
    side = SIZE[1]
    with Image.open(BytesIO(info["png"].read())) as frame:
        if frame.size != (side, side) or frame.mode != "L":
            raise ValueError("视频观测图像格式不匹配")
        im.paste(frame, (0, 0))

    left, right = side+40, SIZE[0]-40
    mark = observatory_mark()
    im.paste(mark, (left, 32), mark)
    write(draw, left+62, 49, "// PROTOSTAR OBSERVATORY", 13, MUTED, "label")
    write(draw, left+62, 79, "长夜月 / 原星观测台", 22, WHITE, "bold")
    opening = page.kind == "opening"
    write(draw, right, 75, "INTRO" if opening else f"STEP  {page.step:02d}", 17, SIGNAL, "label", align="right")
    draw.line((left, 104, right, 104), fill=RULE)
    write(draw, left, 165, page.heading, 41, WHITE, "bold")
    write(draw, right, 162, f"{info['size']} × {info['size']}  FITS", 19, MUTED, align="right")
    if opening:
        caption = (f"本局首帧示例　{row['band']} 波段　曝光 {telescope_number(row['exposureSeconds'])} s"
                   f"　视场边长 {telescope_number(row['fieldWidthDeg'])}°")
        write(draw, left, 211, caption, 18, SIGNAL, width=right-left)
        for i, line in enumerate(page.lines):
            write(draw, left, 270+i*37, line, 23)
    else:
        exposure_readings(draw, page, job, left, right)
    draw.line((left, 486, right, 486), fill=RULE)
    write(draw, left, 527, "对数灰度", 21, WHITE, "bold")
    write(draw, right, 527, "Jy / 像素", 17, MUTED, align="right")
    low, high = info["blackJy"], info["whiteJy"]
    if high > low:
        for x in range(left, right+1):
            level = round(255*(x-left)/(right-left))
            draw.line((x, 547, x, 569), fill=(level,)*3)
        for i, value in enumerate((low, math.sqrt(low*high), high)):
            write(draw, left+i*(right-left)//2, 598, f"{value:.3g}", 17, WHITE,
                  align=("left", "center", "right")[i])
    else:
        write(draw, left, 575, "没有高于显示下限的像素", 19, MUTED)
    write(draw, left, 630, "通量越高越亮，低值和无效值显示为黑色。", 17, MUTED)
    write(draw, left, 672, "开场" if opening else "回放进度", 15, MUTED)
    progress = f"{page.page_no:02d} / {page.pages:02d} 页" if opening else f"{page.index:02d} / {steps:02d} 步"
    write(draw, right, 672, progress, 17, WHITE, "bold", align="right")
    draw.rectangle((left, 688, right, 694), fill=RULE)
    draw.rectangle((left, 688, left+round((right-left)*(serial+1)/total), 694), fill=SIGNAL)
    return im


def overlay(page, job, steps, serial, total, sky_canvas, site=None):
    if page.image_row is not None:
        return exposure_panel(page, job, steps, serial, total)
    im = Image.new("RGB", SIZE, PAPER)
    draw = ImageDraw.Draw(im)
    x0, y0 = ORIGIN
    sx, sy, sw, sh = PANEL
    right, bottom = sx+sw, sy+sh
    opening = page.kind == "opening"
    narrator = page.speaker == "narrator"

    # Masthead. Both version stamps and the observer identity stay above the film.
    mark = observatory_mark()
    im.paste(mark, (x0,26), mark)
    write(draw, x0+63, 31, "// PROTOSTAR OBSERVATORY", 13, MUTED, "label")
    write(draw, x0+63, 72, "长夜月 / 原星观测台", 34, WHITE, "bold")
    for x, label, key in ((504, "当前版本", "renderVersion"), (662, "对局版本", "gameVersion")):
        draw.line((x, 29, x, 73), fill=RULE)
        write(draw, x+13, 41, label, 14, MUTED)
        fit_field(draw, x+13, 70, version_string(job, key), 133, 23)
    actor = (job.get("participants") or {}).get(page.actor,job)
    model, harness = field(actor, "model"), field(actor, "harness")
    badge = model_icon(field(actor, "modelFamily"), model, actor.get("playerNumber"))
    im.paste(badge, (sx, 25), badge)
    for y, label, value in ((30, "观测者", field(actor, "agentName")), (52, "MODEL", model), (74, "HARNESS", harness)):
        write(draw, sx+62, y, label, 13, MUTED, "label")
        fit_field(draw, sx+150, y+1, value or "未登记", sw-150, 18, keep_suffix=True)
    draw.line((x0, 87, right, 87), fill=RULE)

    film = job.get("siteFilm")
    moment = film["moments"][page.board_step] if film else None
    if not page.uses_sky:
        management = job["stationRule"].get("management") or {}
        if page.seeing_map:
            assessment=job.get("atmosphere") if page.heading=="大气判定" else None
            seeing_panel(im,draw,job.get("seeingMap"),job["stationRule"].get("seeing"),assessment)
        else:
            telescope_panel(draw,telescope_catalogue(management),page.telescope_index)
        if moment is None:
            moment = {"t":0,"spent":0,"balance":management.get("budget")}
    else:
        sky_panel(im,draw,page,job,sky_canvas)
    if film and page.uses_sky:
        if page.speaker=="narrator" and page.heading=="观测站移动":
            before=film["moments"][page.previous_board_step]
            moment={**moment,"activity":"movement","cost":None,"spent":before["spent"],"balance":before.get("balance"),
                    "lat":None,"lon":None,"seeing":None}
        if site is not None:
            moment={**moment,"lat":site[0],"lon":site[1]}
        business_panel(im, sky_canvas, film, moment, page, job.get("stationRule") or {})

    # The transcript is set on a shared baseline with the original portrait treatment.
    draw.rectangle((sx, sy, right-1, bottom-1), fill=SURFACE)
    if not narrator and (portrait := actor.get("portraitLayer")) is not None:
        im.paste(portrait, (sx,sy), portrait)
    inner = sx+25
    write(draw, inner, sy+29, "// NARRATION" if narrator else "// OBSERVER LOG", 13, MUTED, "label")
    stamp = "开场" if opening else f"{page.step:02d}"
    stamp_size = 23 if opening else 32
    stamp_w = math.ceil(font(stamp_size, "bold").getlength(stamp))+20
    write(draw, right-25, sy+29, "INTRO" if opening else "STEP", 13, MUTED, "label", align="right")
    draw.rectangle((right-25-stamp_w, sy+40, right-25, sy+82), fill=SIGNAL)
    write(draw, right-25-stamp_w/2, sy+71, stamp, stamp_size, BLACK, "bold", align="center")
    write(draw, inner, sy+86, page.heading, 34, WHITE, "bold", width=sw-65-stamp_w)
    role = ("旁白 · "+field(actor,"agentName") if page.actor else "旁白") if narrator else " / ".join(filter(None,(field(actor,"agentName"), TYPES.get(page.kind,"记录"))))
    write(draw, inner, sy+118, role, 16, MUTED, width=sw-50)
    draw.line((inner, sy+137, right-25, sy+137), fill=RULE)
    for i, line in enumerate(page.lines):
        write(draw, inner, sy+178+i*36, line, 23)
    draw.line((inner, bottom-77, right-25, bottom-77), fill=RULE)
    if page.uses_sky and page.sky and not (opening and moment and not (job.get("stationRule") or {}).get("revealStartCoordinates")):
        lat, lon = site if site is not None else (page.sky.meta.get("lat"), page.sky.meta.get("lon"))
        if moment and moment.get("lat") is not None and site is None:
            lat,lon=moment["lat"],moment["lon"]
        loc = f"纬度 {fmt(lat,2)}°   /   经度 {fmt(lon,2)}°"
        write(draw, inner, bottom-48, loc, 15)
    write(draw, inner, bottom-18, "记录页", 14, MUTED)
    write(draw, right-24, bottom-17, f"{page.page_no:02d} / {page.pages:02d}", 18, WHITE, "bold", align="right")

    # Footer metrics. Match the two upper columns and measure long historical values.
    draw.line((x0, 655, right, 655), fill=RULE)
    if moment and not (film or {}).get("classic"):
        metrics = ((x0,232,"调度时刻",schedule_time(moment["t"])),
                   (280,153,"本步费用",str(moment["cost"]) if moment.get("cost") is not None else "—"),
                   (456,158,"累计支出",str(moment["spent"])),
                   (640,166,"剩余经费",str(moment["balance"]) if moment.get("balance") is not None else "无限"))
    else:
        clock = "模拟时刻" if page.sky and page.sky.meta.get("stationView") else "观测时刻"
        metrics = ((x0,386,clock,observation_time(page.sky.meta.get("t")) if page.sky else "—"),
                   (440,386,"累计曝光",exposure_caption(page).removeprefix("累计曝光  ")))
    for x,width,label,value in metrics:
        write(draw,x,675,label,14,MUTED)
        fit_field(draw,x,702,value,width,23)
    write(draw, sx, 677, "回放进度", 15, MUTED)
    write(draw, right, 677, f"{page.index:02d} / {steps:02d} 步", 17, WHITE, "bold", align="right")
    draw.rectangle((sx, 692, right-1, 699), fill=SURFACE)
    for x in range(sx, right-8, 7):
        draw.line((x, 699, x+7, 692), fill=RULE)
    progress = round(sw * (serial+1) / total)
    if progress:
        draw.rectangle((sx, 692, sx+progress-1, 699), fill=SIGNAL)
    return im
