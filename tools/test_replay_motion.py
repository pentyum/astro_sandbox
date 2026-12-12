from dataclasses import replace
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from replay_storyboard import Cue, Focus, Page, read_sky, station_sky
from replay_overlay import MAP, sky_image
from render_replay import page_shots
from replay_canvas import Camera, web_canvas


def snapshot(step, stars):
    return read_sky({"az": 0, "alt": 25, "radius": 30, "stars": stars}, step)


def source(ref, number, az, alt=26):
    return {"az": az, "alt": alt, "ref": ref, "number": number, "mag": -2, "name": ref,
            "details": {"mag_bp": 0, "mag_rp": 0}}


def strongest_blue(image, xy):
    x, y = map(round, xy[:2])
    return image.crop((x-3, y-3, x+4, y+4)).getextrema()[2][1]


class ReplayMotionTest(unittest.TestCase):
    def test_bright_star_name_on_observation_and_station_frames(self):
        row = source("star:1", 1, 10)
        compact = ["star:1", 10, 26, -2, 0, 0, 0]

        def station(key, point):
            return station_sky({"site": {"lat": 0, "lon": 0}, "t": 0, "sources": [point]}, key)

        pairs = [(snapshot(1, [row]), snapshot(2, [dict(row, starLabel="天狼星")])),
                 (station(3, compact), station(4, compact + ["天狼星"]))]
        with TemporaryDirectory() as tmp, web_canvas(Path(tmp), MAP) as canvas:
            camera = Camera(0, 25, 84)
            x, y = map(round, canvas.project(camera, Focus(1, "1", "", 10, 26))[:2])
            label = (x + 7, y - 17, x + 66, y + 4)
            for plain, named in pairs:
                before = canvas.image(plain, camera)
                after = canvas.image(named, camera)
                self.assertNotEqual(before.crop(label).tobytes(), after.crop(label).tobytes())
                self.assertEqual(before.getpixel((x, y)), after.getpixel((x, y)))

    def test_movie_reticle_uses_the_first_four_gaia_digits(self):
        bright = "Gaia DR3 1234567890123456789"
        target = "Gaia DR3 1734567890123456789"
        stars = [dict(source("A", 1, 10), name=bright, starLabel=bright), dict(source("B", 2, 20), name=target)]
        sky = snapshot(1, stars)
        with TemporaryDirectory() as tmp, web_canvas(Path(tmp), MAP) as canvas:
            camera = Camera(0, 26, 84)
            self.assertEqual(canvas.frame(sky, camera, target_name=target)[1], "Gaia DR3 1734...")
            self.assertEqual(canvas.frame(sky, camera, target_name=bright)[1], "Gaia DR3 1234...")
            self.assertEqual(canvas.frame(sky, camera, target_name="天狼星")[1], "天狼星")
            with patch("replay_overlay.write") as caption:
                sky_image(canvas, sky, camera, Focus(1, "12.1000", target, 20, 26))
            self.assertEqual(caption.call_args.args[3], "#12.1000 Gaia DR3 1734...")

    def test_common_star_travels_across_zero_and_numbers_do_not_link_unrelated_sources(self):
        old = snapshot(1, [source("same", 1, 350), source("departing", 8, 345, 34)])
        new = snapshot(2, [source("same", 9, 10), source("arriving", 8, 15, 34)])
        with TemporaryDirectory() as tmp, web_canvas(Path(tmp), MAP) as canvas:
            camera = canvas.camera(new)
            before = canvas.image(old, camera)
            middle = canvas.image(new, camera, old, .5)
            after = canvas.image(new, camera)
            self.assertEqual(canvas.image(new, camera, old, 0).tobytes(), before.tobytes())
            for az, alt, image, present in [(350,26,before,True), (10,26,after,True),
                                            (0,26.35,middle,True), (350,26,middle,False),
                                            (10,26,middle,False), (0,35,middle,False)]:
                pos = canvas.project(camera, Focus(1,"1","",az,alt))
                if present:
                    self.assertGreater(strongest_blue(image,pos),180)
                else:
                    self.assertLess(strongest_blue(image,pos),120)
            for az in (345,15):
                pos = canvas.project(camera, Focus(1,"8","",az,34))
                level = strongest_blue(middle,pos)
                self.assertGreater(level,100)
                self.assertLess(level,180)

    def test_target_locks_on_speech_frame_and_next_page_starts_from_last_camera(self):
        sky = snapshot(1, [])
        a, b = Focus(1,"1","甲",80,25), Focus(1,"2","乙",170,25)
        page = Page(2,2,"note","思路",[],"",sky,cues=(Cue(1,sky,a),Cue(2,sky,b)))
        with TemporaryDirectory() as tmp, web_canvas(Path(tmp), MAP) as canvas:
            previous = replace(page, camera=canvas.camera(sky))
            shots = list(page_shots(page, previous, [1,2], 120, 30, canvas, 24))
            start = 0
            for (length, travel, state), arrival in zip(shots, (0,36,66), strict=True):
                self.assertEqual(start+travel, arrival)
                if state.focus:
                    self.assertEqual(travel,24)
                    self.assertEqual(state.camera.fov, previous.camera.fov)
                start += length
            self.assertEqual(start,120)
            last = shots[-1][2]
            following, = page_shots(replace(page,cues=()), last, [], 60, 30, canvas, 24)
            self.assertEqual(following[2].camera,last.camera)

            # An early first cue goes directly from the outgoing frame to its target.
            outgoing = replace(previous, sky=snapshot(0, []), camera=Camera(270,25,78))
            early = list(page_shots(page, outgoing, [0,.12], 60, 30, canvas, 24))
            self.assertEqual([(s.focus.number, n) for _,n,s in early], [("1",6),("2",2)])
            self.assertEqual(sum(n for n,_,_ in early),60)

    def test_reticle_glides_between_visible_citations_at_constant_field_of_view(self):
        sky = snapshot(1, [])
        a, b = Focus(1,"1","甲",352,25), Focus(1,"2","乙",8,25)
        with TemporaryDirectory() as tmp, web_canvas(Path(tmp), MAP) as canvas:
            camera = canvas.camera(sky)
            previous = Page(2,2,"note","思路",[],"",sky,camera,a)
            image = sky_image(canvas, sky, camera, b, previous=previous, amount=.5)
            x,y = canvas.project(camera, Focus(1,"","",0,25))[:2]
            pixels = image.crop((int(x)-24,int(y)-24,int(x)+25,int(y)+25))
            red, _, blue = pixels.split()
            gold = sum(1 for r, b in zip(red.tobytes(), blue.tobytes()) if r > 200 and r - b > 80)
            self.assertGreater(gold, 100)
