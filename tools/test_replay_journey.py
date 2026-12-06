import math
import unittest
from itertools import count
from pathlib import Path
from tempfile import TemporaryDirectory

from render_replay import MAP, StationJourney, storyboard
from replay_canvas import Camera, web_canvas


def frame(lat,lon,t=0,source=None):
    return {"site":{"lat":lat,"lon":lon},"t":t,"sources":[source] if source else []}


def record(origin,dest,angle,bearing=90,final=None):
    return {"angle":angle,"endPhase":angle if final is None else final,"bearing":bearing,
            "samples":[{"phase":0,"sky":origin},{"phase":angle,"sky":dest}]}


class StationJourneyTest(unittest.TestCase):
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
