"""Project the archived surface seeing field for the opening of a management replay."""
import base64
import math
from bisect import bisect_right

from PIL import Image, ImageDraw, ImageOps
from replay_style import BLACK, MUTED, PANEL, RULE, SIGNAL, WHITE, font, write


def mollweide(lat, lon):
    """Normalised coordinates on the Mollweide ellipse (east and north positive)."""
    # Snyder, Map Projections: A Working Manual, §31. Bisection is stable at the poles.
    lo, hi = -math.pi/2, math.pi/2
    target = math.pi*math.sin(math.radians(lat))
    for _ in range(40):
        theta = (lo+hi)/2
        if 2*theta+math.sin(2*theta) < target:
            lo = theta
        else:
            hi = theta
    if abs(lat) == 90:
        return 0., math.copysign(1.,lat)
    return lon/180*math.cos(theta), math.sin(theta)


class EqualAreaSurface:
    """Redistribute longitude strips and latitude within each strip by triaxial ellipsoid area."""
    def __init__(self, shape):
        self.b2=(shape["bKm"]/shape["aKm"])**2
        self.c2=(shape["cKm"]/shape["aKm"])**2
        # In surface-normal coordinates dA is proportional to d(sin lat) dlon / |D*n|^4.
        cumulative=[0.]
        previous=None
        for i in range(721):
            m,k=self.section(i/2-180)
            area=self.integral(1,k)/(m*m)
            if previous is not None:
                cumulative.append(cumulative[-1]+(area+previous)/2)
            previous=area
        self.lons=[360*s/cumulative[-1]-180 for s in cumulative]

    def section(self, lon):
        s=math.sin(math.radians(lon))
        m=1-(1-self.b2)*s*s
        return m, math.sqrt(max(0,1-self.c2/m))

    @staticmethod
    def integral(u,k):
        if k<1e-8:
            return u
        return (u/(1-(k*u)**2)+math.atanh(k*u)/k)/2

    def forward(self, lat, lon):
        i=min(719,max(0,int((lon+180)*2)))
        fraction=(lon+180)*2-i
        alon=self.lons[i]+fraction*(self.lons[i+1]-self.lons[i])
        _,k=self.section(lon)
        sine=self.integral(math.sin(math.radians(lat)),k)/self.integral(1,k)
        return math.degrees(math.asin(max(-1,min(1,sine)))),alon

    def geographic(self, beta, alon):
        i=min(719,max(0,bisect_right(self.lons,alon)-1))
        lon=-180+(i+(alon-self.lons[i])/(self.lons[i+1]-self.lons[i]))/2
        _,k=self.section(lon)
        target=math.sin(math.radians(beta))*self.integral(1,k)
        low,high=-1.,1.
        for _ in range(34):
            u=(low+high)/2
            if self.integral(u,k)<target:
                low=u
            else:
                high=u
        lat=math.degrees(math.asin((low+high)/2)) if abs(beta)<90 else beta
        return lat,lon

    def raster(self, grid):
        # Pillow interpolates the inverse map between the corners of each small tile.
        w,h=grid.size
        xs=list(range(0,w,6))+[w]
        ys=list(range(0,h,6))+[h]
        mesh=[]
        previous=[]
        for y in ys:
            row=[]
            for x in xs:
                lat,lon=self.geographic(90-y*180/h,x*360/w-180)
                row.append(((lon+180)*w/360,(90-lat)*h/180))
            if previous:
                for i in range(len(xs)-1):
                    mesh.append(((xs[i],last_y,xs[i+1],y),previous[i]+row[i]+row[i+1]+previous[i+1]))
            previous,last_y=row,y
        return grid.transform((w,h),Image.Transform.MESH,mesh,Image.Resampling.BILINEAR)


def project_field(grid, size, atlas=None):
    if atlas:
        grid=atlas.raster(grid)
    width, height = size
    mesh = []
    # Each screen row covers a single latitude; longitude varies linearly across it.
    for y in range(height):
        north = 1-2*(y+.5)/height
        theta = math.asin(north)
        lat = math.asin((2*theta+math.sin(2*theta))/math.pi)
        source_y = (.5-lat/math.pi)*grid.height
        half_span = grid.width/(2*math.cos(theta))
        west, east = grid.width/2-half_span, grid.width/2+half_span
        mesh.append(((0,y,width,y+1),(west,source_y,west,source_y,east,source_y,east,source_y)))
    return grid.transform(size,Image.Transform.MESH,mesh,Image.Resampling.BILINEAR)


def scale_intervals(angle, width):
    # Use a multiple of the correlation length only if a single interval would be too small to read.
    unit = angle*width/360
    if unit >= 20:
        return 1
    power = 10**math.floor(math.log10(32/unit))
    return next(n*power for n in (1,2,5,10) if n*power*unit >= 32)


def equator_scale(draw, cx, cy, width, angle, atlas=None):
    intervals = scale_intervals(angle,width)
    span = angle*intervals*width/360
    if atlas:
        # The rule uses a centre angle. Convert the endpoint's radial longitude to its normal longitude.
        half=math.radians(angle*intervals/2)
        lon=math.degrees(math.atan2(math.sin(half),atlas.b2*math.cos(half)))
        span=atlas.forward(0,lon)[1]*width/180
    x1, x2 = cx-span/2, cx+span/2
    label = f"相关角距 {angle:g}°"
    if intervals>1:
        label += f" × {intervals} = {angle*intervals:g}°"
    half_label = font(15,"bold").getlength(label)/2+6
    draw.rectangle((cx-half_label,cy-33,cx+half_label,cy-11),fill=BLACK)
    write(draw,cx,cy-16,label,15,SIGNAL,"bold",align="center")
    for ink,thickness in ((BLACK,5),(SIGNAL,2)):
        draw.line((x1,cy,x2,cy),fill=ink,width=thickness)
        for px in (x1,x2):
            draw.line((px,cy-6,px,cy+6),fill=ink,width=thickness)
        if intervals>1 and span/intervals>=5:
            for i in range(1,intervals):
                px=x1+i*span/intervals
                draw.line((px,cy-3,px,cy+3),fill=ink,width=thickness)


def colors(levels):
    return ImageOps.colorize(levels,black="#302b69",mid="#228e8a",white="#f9df6c")


def thermal_panel(draw, atmosphere, thermal):
    write(draw,54,147,"大气热逃逸判定",30,WHITE,"bold")
    write(draw,798,145,"按等体积半径计算",17,MUTED,align="right")
    write(draw,54,192,"v = √(2GM / R)     λ = m v² / (2 k T)     f = (1 + λ) exp(−λ)",23,WHITE)
    write(draw,54,230,f"GM = {atmosphere['gmKm3s2']:.6g} km³/s²     R = {atmosphere['radiusKm']:.6g} km     逃逸速度 v = {atmosphere['escapeKms']:.5g} km/s",19,MUTED)
    write(draw,54,265,f"外逸层温度 T = {atmosphere['referenceK']:.5g} K × {thermal['temperatureFactor']:g} ≈ {atmosphere['exobaseK']:.5g} K",21,WHITE)
    write(draw,54,302,f"逃逸通量占向外通量的比例 ≤ {thermal['maxEscapeFluxPpm']:g} ppm 即可保留",21,WHITE)
    columns=(54,262,420,548,724)
    for x,label in zip(columns,("气体","粒子质量 / u","λ","逃逸占比 / ppm","判定")):
        write(draw,x,349,label,17,MUTED)
    for index,row in enumerate(atmosphere["gases"]):
        y=391+index*43
        draw.line((54,y-30,798,y-30),fill=RULE)
        gas=row["gas"]
        ppm=row["escapeFluxPpm"]
        values=(f"{gas['name']}  {gas['symbol']}",f"{gas['massU']:g}",
                "∞" if row["lambda"] is None else f"{row['lambda']:.4g}",
                "< 1e-99" if ppm<1e-99 else f"{ppm:.4g}","可保留" if row["retained"] else "逸散")
        for col,(x,value) in enumerate(zip(columns,values)):
            write(draw,x,y,value,19,SIGNAL if col==4 and row["retained"] else WHITE)
    status="至少一种气体可保留，计入大气视宁度" if atmosphere["present"] else "五种气体均无法保留，视宁度为零"
    write(draw,54,619,status,22,WHITE,"bold")


def seeing_panel(im, draw, surface, config, atmosphere=None):
    left, top, right, bottom = 32,100,822,641
    draw.rectangle((left,top,right-1,bottom-1),fill=PANEL)
    if atmosphere and atmosphere.get("gases"):
        thermal_panel(draw,atmosphere,config["thermal"])
        return
    if atmosphere and not atmosphere["present"]:
        x = (left+right)//2
        write(draw,x,248,"v = √(2GM / R)",38,WHITE,align="center")
        write(draw,x,327,f"GM = {atmosphere['gmKm3s2']:.6g} km³/s²    R = {atmosphere['radiusKm']:.6g} km",22,MUTED,align="center")
        write(draw,x,405,f"逃逸速度 {atmosphere['escapeKms']:.6g} km/s < 大气阈值 {atmosphere['thresholdKms']:.6g} km/s",25,WHITE,align="center")
        return
    write(draw,left+18,top+44,"全球视宁度",30,WHITE,"bold")
    if not surface:
        status = "此存档未记录分布图" if config else "本局未启用视宁度模拟"
        write(draw,(left+right)//2,(top+bottom)//2,status,21,MUTED,align="center")
        return
    write(draw,right-18,top+40,"摩尔威德等积投影 · 天顶 500 nm",17,MUTED,align="right")
    x,y,width,height = 95,170,688,344
    cx,cy = x+width/2,y+height/2
    shape=surface.get("shape")
    atlas=EqualAreaSurface(shape) if shape and shape["aKm"]!=shape["cKm"] else None
    def point(lat, lon):
        if atlas:
            lat,lon=atlas.forward(lat,lon)
        east,north = mollweide(lat,lon)
        return cx+east*width/2, cy-north*height/2

    low,high = surface["minimum"],surface["maximum"]
    if high>low:
        data = base64.b64decode(surface["levels"],validate=True)
        grid = Image.frombytes("L",(surface["width"],surface["height"]),data)
        levels = project_field(grid,(width,height),atlas)
    else:
        levels = Image.new("L",(width,height),0 if high==0 else 128)
    mask = Image.new("L",(width,height))
    ImageDraw.Draw(mask).ellipse((0,0,width-1,height-1),fill=255)
    im.paste(colors(levels),(x,y),mask)
    lines = ImageDraw.Draw(im,"RGBA")
    grid_color = (240,245,244,75)
    for lon in range(-120,121,60):
        lines.line([point(lat,lon) for lat in range(-90,91,2)],fill=grid_color)
    for lat in (-60,-30,0,30,60):
        start,end = point(lat,-180),point(lat,180)
        lines.line([point(lat,lon) for lon in range(-180,181,4)] if atlas else [start,end],fill=grid_color)
        label = "赤道" if lat==0 else f"{abs(lat)}°"+("N" if lat>0 else "S")
        write(draw,start[0]-8,round(start[1])+5,label,14,MUTED,align="right")
    draw.ellipse((x,y,x+width-1,y+height-1),outline=RULE)
    for lon in (-120,-60,0,60,120):
        px,py = point(-12,lon)
        label = "0°" if lon==0 else f"{abs(lon)}°"+("E" if lon>0 else "W")
        half = font(13).getlength(label)/2+3
        lines.rectangle((px-half,py-10,px+half,py+7),fill=(20,22,25,185))
        write(draw,px,round(py)+4,label,13,WHITE,align="center")
    if config:
        equator_scale(draw,cx,cy,width,config["correlationDeg"],atlas)
    if high>low:
        write(draw,x,568,"天顶视宁度 / 角秒",18,WHITE)
        ramp = Image.frombytes("L",(256,1),bytes(range(256)))
        bx,by,bw = x+202,553,360
        im.paste(colors(ramp).resize((bw,14)),(bx,by))
        for pos,value in ((0,low),(.5,math.sqrt(low*high)),(1,high)):
            write(draw,bx+round(pos*(bw-1)),590,f"{value:.3g}",16,WHITE,align="center")
        write(draw,right-21,567,"对数色标",15,MUTED,align="right")
        spacing=360/surface["width"]
        sampling=f"经纬网格采样间隔 {spacing:g}°"
        if config and config["correlationDeg"]<spacing:
            sampling+=" · 单个相关角距小于网格间隔"
        write(draw,x,624,sampling,14,MUTED)
    else:
        status = "无大气展宽" if high==0 else "全球一致"
        write(draw,x,575,f"{status}　{high:g} 角秒",21,WHITE,"bold")
    if config:
        write(draw,right-21,624,"比例尺沿赤道量取",14,MUTED,align="right")
