import unittest
from prepare_audit_runs import business_summary
from unittest.mock import patch
from PIL import Image, ImageColor
from replay_overlay import MAP, overlay
from replay_style import SIGNAL, write
from replay_storyboard import Page, opening_pages, station_sky, storyboard
from replay_seeing import EqualAreaSurface, equator_scale, mollweide, project_field, scale_intervals
import math
from PIL import ImageDraw


class OperationsTest(unittest.TestCase):
    def test_facility_narration_precedes_observer_and_uses_the_recorded_installation(self):
        job = {"steps":[{"step":1, "type":"build_site", "charge":{"surveyStep":7}, "reason":"根据勘测选址。"},
                        {"step":2, "type":"equip", "thought":"需要更深的极限星等。"}],
               "siteFilm":{"moments":[{}, {"activity":"build_site","siteId":1,"instrument":"巡天镜","cost":1200},
                                      {"activity":"equip","siteId":1,"instrument":"深场镜","cost":3500}]}}
        pages, _ = storyboard(job)
        for step, instrument in [(1,"巡天镜"),(2,"深场镜")]:
            operation, observer = [p for p in pages if p.step==step]
            self.assertEqual((operation.speaker,observer.speaker),("narrator","observer"))
            self.assertIn(instrument,operation.speech)
            self.assertIn("1号台址",operation.speech)
            self.assertEqual(operation.board_step,step)
            self.assertIsNone(operation.journey)
        self.assertIn("第7步",next(p.speech for p in pages if p.step==1))

    def test_business_footer_replaces_exposure_and_only_shows_measured_seeing(self):
        film = {"sites": [], "moments": [
            {"activity": "opening", "step": 0, "t": 0, "cost": None, "spent": 0, "balance": None},
            {"activity": "survey", "step": 1, "t": 0, "cost": 1, "spent": 1, "balance": None, "seeing": 0},
        ]}
        def positions(job, step):
            sky = station_sky({"site":{"lat":34,"lon":121},"t":0,"sources":[]},0)
            page = Page(step,step,"opening" if not step else "observation","开局",[],"",sky,board_step=step)
            with patch("replay_overlay.write", wraps=write) as labels:
                overlay(page,job,2,step,2,Image.new("RGB",MAP))
            return {call.args[3]:call.args[2] for call in labels.call_args_list}
        opening = positions({"siteFilm":film},0)
        for name in ("本步费用","累计支出","剩余经费"):
            self.assertGreater(opening[name],655)
        self.assertNotIn("累计曝光",opening)
        self.assertNotIn("台址视宁度",opening)
        self.assertFalse(any(text.startswith("纬度 ") for text in opening))
        self.assertIn("台址视宁度",positions({"siteFilm":film},1))
        self.assertIn("累计曝光",positions({},0))

    def test_telescope_catalogue_uses_saved_parameters_and_tracks_the_narrated_row(self):
        scopes = [dict(id=f"scope_{i}", name=f"选配镜{i}", apertureMm=100+i, fieldRadiusDeg=5+i,
                       price=870+i, perSecond=0.17) for i in range(16)]
        # Distinct IDs can have the same display name.
        scopes[5]["name"] = scopes[4]["name"]
        rule = {"management":{"fundingMode":"finite","budget":9000,"buildCost":300,"telescopes":scopes,
                              "surveyPerSecond":0.37,"surveyMaxSeconds":2.75,"surveyNoiseFactor":3.25,"surveyApertureMm":63}}
        job = {"stationRule":rule,"steps":[{"type":"note","text":"开始。"}]}
        pages, steps = storyboard(job)
        intros = [page for page in pages if page.telescope_index is not None]
        self.assertEqual(list(dict.fromkeys(p.telescope_index for p in intros)),list(range(17)))
        self.assertLess(max(i for i,p in enumerate(pages) if p.heading=="本局规则"),pages.index(intros[0]))
        self.assertLess(pages.index(intros[-1]),next(i for i,p in enumerate(pages) if p.step))
        for index in (0,1,4,5,16):
            blocks = [p for p in intros if p.telescope_index==index]
            self.assertTrue(all(p.speaker=="narrator" and p.step==0 for p in blocks))
            spoken = "".join(p.speech for p in blocks)
            if index == 0:
                expected = ("便携望远镜","开局自带","G波段","63毫米口径","180度","2.75秒","0.37经费","3.25")
            else:
                i = index-1
                expected = (scopes[i]["name"],f"{100+i}毫米",f"{5+i}度",str(870+i),"0.17")
            for value in expected:
                self.assertIn(value,spoken)
            with patch("replay_overlay.write",wraps=write) as fields:
                frame = overlay(blocks[0],job,steps,0,len(pages),None)
            labels = [c.args[3] for c in fields.call_args_list]
            start = index//5*5
            display_ids = ["开局自带 · G 波段"]+[s["id"] for s in scopes]
            self.assertEqual([label for label in labels if label in display_ids],display_ids[start:start+5])
            if index == 0:
                self.assertTrue(any("2.75 秒" in label and "3.25 倍" in label for label in labels))
            for row in range(min(5,len(display_ids)-start)):
                self.assertEqual(frame.getpixel((42,220+row*76))==ImageColor.getrgb(SIGNAL),row==index-start)
        classic, _ = storyboard({"steps":[{"type":"note","text":"开始。"}]})
        self.assertFalse(any(p.telescope_index is not None for p in classic))

    def test_square_survey_preserves_width_in_narration_and_canvas(self):
        from replay_canvas import Canvas
        from replay_storyboard import read_sky, telescope_catalogue, telescope_introduction
        config = dict(surveyApertureMm=40,surveyMaxSeconds=60,surveyNoiseFactor=5,
                      surveyPerSecond=.2,surveyFieldWidthDeg=60)
        text = telescope_introduction(telescope_catalogue(config),0)
        self.assertIn("方形视场边长60度",text)
        self.assertIn("最多曝光60秒",text)
        survey = read_sky(dict(radius=30,fieldWidthDeg=60),1)
        self.assertEqual(("方形边长",60),survey.field_extent)
        self.assertEqual(60,Canvas.cone(survey)["fieldWidthDeg"])
        legacy = read_sky(dict(radius=30),2)
        self.assertEqual(("查询半径",30),legacy.field_extent)
        self.assertNotIn("fieldWidthDeg",Canvas.cone(legacy))

    def test_fixed_station_fields_are_narrated_and_displayed_as_widths(self):
        scopes = [dict(id=f"s{i}", name=f"台址镜{i}", apertureMm=100, fieldWidthDeg=width, price=80, perSecond=.2)
                  for i, width in enumerate([3, 1.5, 1])]
        job = {"stationRule":{"management":dict(telescopes=scopes,surveyMaxSeconds=60,surveyApertureMm=40,
                  surveyNoiseFactor=5,surveyFieldWidthDeg=60,surveyPerSecond=.2,budget=100,buildCost=1)}}
        pages = opening_pages(job,None)
        spoken = "".join(p.speech for p in pages if p.telescope_index == 1)
        self.assertIn("方形视场边长3度",spoken)
        self.assertIn("视场最宽",spoken)
        page = next(p for p in pages if p.telescope_index == 2)
        with patch("replay_overlay.write",wraps=write) as labels:
            overlay(page,job,1,0,len(pages),None)
        self.assertIn("边长 1.5",[c.args[3] for c in labels.call_args_list])

    def test_narrator_counts_only_installed_telescopes_then_shows_the_surface(self):
        portable = dict(surveyApertureMm=50,surveyMaxSeconds=2,surveyNoiseFactor=5,surveyPerSecond=.2)
        scope = dict(apertureMm=40,fieldRadiusDeg=6,price=82,perSecond=1)
        for count, first in [(1,"本局可选一款"),(2,"以下为两款"),(3,"以下为三款"),(16,"以下为十六款")]:
            scopes = [dict(scope,name=f"设备{i}",id=f"scope{i}") for i in range(1,count+1)]
            rule = {"management":dict(portable,telescopes=scopes,budget=100,buildCost=1)}
            job = {"stationRule":rule,"seeingMap":dict(width=2,height=1,levels="AP8=",minimum=.3,maximum=1.7)}
            pages = opening_pages(job,None)
            for i in range(count+1):
                spoken = "".join(p.speech for p in pages if p.telescope_index==i)
                if i == 0:
                    self.assertIn("便携望远镜",spoken)
                    self.assertIn("50毫米口径",spoken)
                elif i == 1:
                    self.assertTrue(spoken.startswith(first))
                    self.assertIn("第1款是设备1" if count>1 else "是设备1",spoken)
                else:
                    self.assertTrue(spoken.startswith("最后一款是" if i==count else f"第{i}款是"))
            self.assertEqual(pages[-2].telescope_index,count)
            card = pages[-1]
            self.assertTrue(card.seeing_map)
            self.assertTrue(card.speech.startswith("以下为本局视宁度分布图。"))
            frame = overlay(card,job,1,0,len(pages),None)
            self.assertNotEqual(frame.getpixel((154,324)),frame.getpixel((725,324)))
        for value,spoken in [(0,"零角秒"),(1.5,"1.5角秒")]:
            job["seeingMap"]=dict(width=1,height=1,levels="AA==",minimum=value,maximum=value)
            card=opening_pages(job,None)[-1]
            self.assertIn(spoken,card.speech)
            frame=overlay(card,job,1,0,1,None)
            self.assertEqual(frame.getpixel((154,324)),frame.getpixel((725,324)))
        del job["seeingMap"]
        self.assertIn("未启用",opening_pages(job,None)[-1].speech)
        self.assertFalse(any(p.seeing_map for p in opening_pages({},None)))

    def test_management_narrates_seeing_parameters_only_over_the_map(self):
        seeing = dict(correlationDeg=12.5,medianArcsec=1.53,logScatter=.31,escapeThresholdKms=5.6)
        rules = {"management":{"buildCost":800,"budget":2000},"seeing":seeing}
        job = {"stationRule":rules,"seeingMap":dict(width=2,height=1,levels="AP8=",minimum=.2,maximum=4.3)}
        pages = opening_pages(job,None)
        intro = "".join(p.speech for p in pages if not p.seeing_map)
        over_map = "".join(p.speech for p in pages if p.seeing_map)
        for value in ("12.5度","1.53角秒","0.31","每秒5.6千米"):
            self.assertIn(value,over_map)
            self.assertNotIn(value,intro)
        classic = opening_pages({"stationRule":{"seeing":seeing}},None)
        self.assertIn("12.5度","".join(p.speech for p in classic))

    def test_airless_scene_uses_only_requested_line_and_formula(self):
        atmosphere=dict(present=False,gmKm3s2=4902.8,radiusKm=1737.4,escapeKms=2.3757,thresholdKms=5)
        job={"stationRule":{"seeing":{"correlationDeg":10,"logScatter":.3,"medianArcsec":1.5,"escapeThresholdKms":5}},"atmosphere":atmosphere}
        cards=[p for p in opening_pages(job,None) if p.seeing_map]
        self.assertEqual([p.speech for p in cards],["经过计算，本星球没有大气，因此不考虑视宁度"])
        with patch("replay_seeing.write", wraps=write) as labels:
            overlay(cards[0],job,1,0,1,None)
        text=" ".join(call.args[3] for call in labels.call_args_list)
        self.assertIn("√(2GM / R)",text)
        self.assertIn("2.3757 km/s < 大气阈值 5 km/s",text)
        self.assertNotIn("投影",text)

    def test_jeans_scene_uses_recorded_results_and_only_maps_retained_atmospheres(self):
        rule=dict(correlationDeg=10,logScatter=.3,medianArcsec=1.5,thermal=dict(temperatureFactor=4,maxEscapeFluxPpm=1))
        names=[("氢气","H₂"),("氦气","He"),("氮气","N₂"),("氧气","O₂"),("二氧化碳","CO₂")]
        gases=[dict(gas=dict(name=n,symbol=s,massU=i+2),retained=False,escapeFluxPpm=5.25,**{"lambda":0.9}) for i,(n,s) in enumerate(names)]
        atmosphere=dict(gmKm3s2=4902.8,radiusKm=1737.4,escapeKms=2.3757,referenceK=240,exobaseK=960,gases=gases)
        for present in (False,True):
            atmosphere["present"]=gases[-1]["retained"]=present
            gases[-1]["escapeFluxPpm"]=0 if present else 2.75
            job=dict(stationRule=dict(seeing=rule),atmosphere=atmosphere)
            if present:
                job["seeingMap"]=dict(width=1,height=1,levels="AA==",minimum=1.5,maximum=1.5)
            cards=[p for p in opening_pages(job,None) if p.seeing_map]
            self.assertEqual("大气判定",cards[0].heading)
            if present:
                self.assertIn("可以保留二氧化碳",cards[0].speech)
                self.assertEqual("视宁度分布",cards[1].heading)
            else:
                self.assertEqual([p.speech for p in cards],["经过计算，本星球没有大气，因此不考虑视宁度"])
            with patch("replay_seeing.write",wraps=write) as labels:
                overlay(cards[0],job,1,0,1,None)
            visible=" ".join(c.args[3] for c in labels.call_args_list)
            for item in ("960 K","λ","5.25","1 ppm",*(n for n,_ in names)):
                self.assertIn(item,visible)
            self.assertNotIn("投影",visible)

    def test_mollweide_grid_and_equatorial_scale_match_surface_angles(self):
        self.assertAlmostEqual(mollweide(0,90)[0],.5)
        self.assertEqual(mollweide(90,120),(0.,1.))
        # A latitude band with a longitudinal step checks both inverse axes away from the equator.
        source=Image.new("L",(360,180),0)
        ImageDraw.Draw(source).rectangle((180,30,269,59),fill=255)
        size=(688,344)
        projected=project_field(source,size)
        for lat,lon,level in [(45,45,255),(65,45,0),(45,-45,0),(45,100,0),(-45,45,0)]:
            east,north=mollweide(lat,lon)
            self.assertEqual(projected.getpixel((int((1+east)*344),int((1-north)*172))),level)
        for angle in (.1,3,15,180):
            n=scale_intervals(angle,688)
            self.assertEqual(n==1,angle>=15)
            span=angle*n*688/360
            self.assertLessEqual(angle*n,180)
            frame=Image.new("RGB",size)
            equator_scale(ImageDraw.Draw(frame),344,172,688,angle)
            for x in (344-span/2,344+span/2):
                self.assertEqual(frame.getpixel((int(x),172)),ImageColor.getrgb(SIGNAL))

    def test_triaxial_map_matches_surface_area_and_preserves_coordinates(self):
        atlas=EqualAreaSurface(dict(aKm=13,bKm=11.4,cKm=9.1))
        def area_y(lat,lon):
            beta,l=atlas.forward(lat,lon)
            return math.sin(math.radians(beta)), math.radians(l)
        def area_ratio(lat,lon):
            h=.001
            db=area_y(lat+h,lon)[0]-area_y(lat-h,lon)[0]
            dl=area_y(lat,lon+h)[1]-area_y(lat,lon-h)[1]
            la,lo=map(math.radians,(lat,lon))
            nx,ny,nz=math.cos(la)*math.cos(lo),math.cos(la)*math.sin(lo),math.sin(la)
            return db*dl*(13**2*nx*nx+11.4**2*ny*ny+9.1**2*nz*nz)**2/math.cos(la)
        for lat,lon in [(60,32),(-34,179.8),(0,0),(89.9,-90)]:
            a,b=atlas.geographic(*atlas.forward(lat,lon))
            self.assertAlmostEqual(a,lat,places=5)
            self.assertAlmostEqual(b,lon,places=7)
            self.assertAlmostEqual(area_ratio(lat,lon)/area_ratio(0,0),1,delta=.003)

    def test_costs_and_parallel_seconds_count_the_half_open_union(self):
        events=[]
        def add(activity,site,t,seconds=0):
            charge={"activity":activity,"siteId":site,"cost":0.13,"telescope":"wide"}
            events.append({"step":len(events)+1,"event":{"charge":charge,"lat":0,"lon":1,"t":t,"exposureSeconds":seconds}})
        add("survey",None,0,1)
        for site in (1,2,3):add("build_site",site,1)
        add("exposure",1,2,10)
        add("exposure",2,2,5)
        add("exposure",3,4,3)
        add("exposure",2,7,1)
        add("exposure",3,12,2)
        summary=business_summary(events,{"fundingMode":"unlimited"})
        self.assertEqual(summary["peakParallelSites"],3)
        self.assertEqual(summary["parallelSeconds"],"6")
        self.assertEqual(summary["totalSpent"],"1.17")
        self.assertIsNone(summary["balance"])

    def test_rental_costs_are_separate_from_the_tenants_own_station_numbers(self):
        cfg = {"pvp": True, "budget": 100}
        paid = [{"tenant": "A", "owner": "B", "rent": "3.50", "step": 1}]
        events = [{"step": 1, "event": {"charge": {"activity": "rented_exposure", "cost": "5.00", "siteId": 1},
                                         "t": 10, "exposureSeconds": 3}}]
        a = business_summary(events, cfg, run="A", payments=paid, reserved=7)
        self.assertEqual(("3.50", "1.50", "88.00"), (a["rentPaid"], a["instrumentAndFacilityCost"], a["available"]))
        self.assertEqual(1, a["exposureCount"])
        self.assertEqual("B", a["rentedExposures"][0]["owner"])
        self.assertEqual([], a["sites"])
        b = business_summary([], cfg, run="B", payments=paid)
        self.assertEqual("103.50", b["balance"])
