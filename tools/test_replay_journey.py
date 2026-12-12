import base64
import math
import unittest
import io
import wave
from itertools import count
from pathlib import Path
from tempfile import TemporaryDirectory

from replay_speech import HZ
from replay_overlay import MAP
from replay_storyboard import Page, StationJourney, storyboard
from replay_timeline import append_audio, audio_timeline
from replay_canvas import Camera, web_canvas


def frame(lat,lon,t=0,source=None):
    return {"site":{"lat":lat,"lon":lon},"t":t,"sources":[source] if source else []}


def record(origin,dest,angle,bearing=90,final=None):
    return {"angle":angle,"endPhase":angle if final is None else final,"bearing":bearing,
            "samples":[{"phase":0,"sky":origin},{"phase":angle,"sky":dest}]}


class StationJourneyTest(unittest.TestCase):
    def test_globe_draws_the_brightness_boundary_for_the_selected_epoch(self):
        width,height=120,61
        # Eastern longitudes are day at the first epoch; the whole body is night at the second.
        mask=bytearray((width*height+7)//8)
        for y in range(height):
            for x in range(width//2):
                i=y*width+x
                mask[i//8]|=1<<(i%8)
        def grid(bits):
            # Two meridians cross east edges on every row and diagonals on every nonpolar row.
            cuts=bytes([128])*(2*height+2*(height-1)) if any(bits) else b""
            return dict(width=width,height=height,dayBits=base64.b64encode(bits).decode(),edgeCuts=base64.b64encode(cuts).decode())
        film=dict(initialLon=0,sites=[],players=[],moments=[
            dict(step=i,illumination=dict(brightnessEpoch=i,lights=[])) for i in (0,1)],
            daylightMaps={"0.0":grid(mask),"1.0":grid(bytes(len(mask)))})
        with TemporaryDirectory() as work,web_canvas(Path(work),MAP) as canvas:
            canvas.load_globe(film,200)
            lit=next(canvas.globe_frames(0,0,1,30)).convert("RGB")
            dark=next(canvas.globe_frames(1,0,1,30)).convert("RGB")
        self.assertEqual((21,33,44),lit.getpixel((62,108)))
        self.assertEqual((80,84,67),lit.getpixel((138,108)))
        self.assertEqual((21,33,44),dark.getpixel((138,108)))
        self.assertIn((242,223,151),[lit.getpixel((x,108)) for x in range(90,108)])

    def test_opening_notes_and_motion_precede_first_exposure(self):
        initial=frame(0,-20,source=["body:primary",90,50,-20,0,0,100])
        route=record(frame(0,-20,42),frame(0,20,42),math.radians(40))
        row={"type":"observation","step":2,"t":42,"lat":0,"lon":20,"radius":5,"stars":[],
             "move":{"bearingDeg":90,"distanceKm":3},"exposureSeconds":"1.250","reason":"观测"}
        pages,_=storyboard({"openingSky":initial,"stationRule":{"lat":0,"lon":-20},
                            "steps":[{"type":"note","step":1,"text":"准备。"},dict(row,journey=route)]})
        opening=pages[0].sky
        self.assertTrue(all(p.sky is opening for p in pages if p.step<2))
        self.assertEqual((opening.meta["t"],opening.meta["lon"],opening.stars[0][0]),(0,-20,"body:primary"))
        movement, observation = [p for p in pages if p.step==2]
        self.assertEqual((movement.exposure_ms,observation.exposure_ms),(0,1250))
        self.assertIs(movement.sky,movement.journey.destination)
        self.assertEqual(movement.sky.meta["t"],42)
        self.assertEqual((observation.sky.step,observation.sky.radius),(2,5))
        legacy,_=storyboard({"steps":[row]})
        self.assertTrue(all(p.sky is None for p in legacy if p.speaker=="narrator"))

    def test_page_turns_and_route_use_the_actual_voice_sample_clock(self):
        route=StationJourney(record(frame(0,0),frame(0,30),math.pi/6),count(-1,-1))
        pages=[Page(0,0,"opening","开场",["开场"],"开场",None),
               Page(1,1,"observation","移动",["第一句"],"第一句",None,journey=route),
               Page(1,1,"observation","移动",["第二句"],"第二句",None,journey=route),
               Page(1,1,"observation","观测",["观测"],"观测",None)]
        with TemporaryDirectory() as d:
            voices=[]
            lengths=(1000,HZ+10,2*HZ-27,1000)
            for i,n in enumerate(lengths):
                path=Path(d)/f"{i}.wav"
                with wave.open(str(path),"wb") as w:
                    w.setparams((1,2,HZ,0,"NONE","not compressed"));w.writeframes(b"\x01\x00"*n)
                voices.append(path)
            for fps in (15,20,30):
                slots=audio_timeline(pages,voices,fps,.85)
                clock=slots[1].movement;spf=HZ//fps
                self.assertIs(clock,slots[2].movement)
                self.assertIsNone(slots[0].movement);self.assertIsNone(slots[-1].movement)
                self.assertEqual(clock.first,slots[1].first)
                self.assertEqual(clock.depart*spf,slots[1].first*spf+slots[1].lead_samples)
                self.assertEqual(slots[2].lead_samples,0)
                self.assertGreater(clock.progress(slots[2].first),0)
                self.assertLess(clock.progress(slots[2].first),1)
                self.assertTrue(0<=clock.arrive*spf-(slots[2].first*spf+lengths[2])<spf)
                self.assertEqual(clock.last+1,slots[3].first)
                self.assertEqual(clock.first+1,slots[3].first-slots[3].spin_offset)
                track=io.BytesIO()
                for slot,voice in zip(slots,voices):
                    append_audio(voice,track,slot,fps)
                pcm=track.getvalue()
                self.assertFalse(any(pcm[clock.first*spf*2:clock.depart*spf*2]))
                self.assertEqual(pcm[clock.depart*spf*2],1)
                self.assertFalse(any(pcm[clock.arrive*spf*2:slots[3].first*spf*2]))

    def test_directed_route_crossing_north_pole_and_multi_lap(self):
        length=math.radians(155.951724)
        journey=StationJourney(record(frame(-33.16,-83.343),frame(57.208276,96.657),length,0),count(-1,-1))
        home=Camera(10,30,130)
        for degrees,expected in ((60,26.84),(123.16,90),(150,63.16)):
            _,_,_,(lat,lon),camera=journey.view(math.radians(degrees)/length,home)
            self.assertAlmostEqual(lat,expected)
            if degrees!=123.16:self.assertAlmostEqual(lon,-83.343 if degrees<123.16 else 96.657)
            self.assertEqual(camera.fov,130)
        self.assertEqual(journey.view(1,home)[-1],home)
        loop={"angle":2.5*math.pi,"endPhase":math.pi/2,"bearing":90,
              "samples":[{"phase":p,"sky":frame(0,lon)} for p,lon in [(0,0),(math.pi/2,90),(math.tau,0)]]}
        journey=StationJourney(loop,count(-1,-1))
        self.assertAlmostEqual(journey.view(.8,home)[3][1],0,places=7)
        self.assertEqual(journey.view(1,home)[3],(0,90))

    def test_ellipsoid_journey_reports_normal_latitude_between_recorded_samples(self):
        route=record(frame(0,0),frame(90,0),math.pi/2,0)
        route["surfaceTrack"]={"shape":{"aKm":10,"bKm":8,"cKm":6},
                               "u":{"x":1,"y":0,"z":0},"v":{"x":0,"y":0,"z":1}}
        journey=StationJourney(route,count(-1,-1))
        lat,lon,bearing=journey.position(math.pi/4)
        self.assertAlmostEqual(lat,math.degrees(math.atan(10/6)))
        self.assertAlmostEqual(lon,0)
        self.assertAlmostEqual(bearing,0)

    def test_midroute_stars_follow_the_observers_horizon(self):
        # A star over longitude zero is due east at departure, at zenith midway, then due west.
        travel=record(frame(0,-45,source=["star:a",90,45,-2,0,0,0]),
                      frame(0,45,source=["star:a",270,45,-2,0,0,0]),math.pi/2)
        j=StationJourney(travel,count(-1,-1))
        with TemporaryDirectory() as tmp, web_canvas(Path(tmp),MAP) as canvas:
            left,right,u,site,cam=j.view(.5,Camera(0,89,90))
            image=canvas.station_image(left,right,cam,u,site)
            x,y=MAP[0]//2,round(MAP[1]/2- (MAP[0]/2)*math.tan(math.radians(1)))
            self.assertGreater(image.crop((x-3,y-3,x+4,y+4)).getextrema()[2][1],180)
