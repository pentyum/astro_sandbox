import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from replay_canvas import web_canvas
from replay_overlay import MAP
from replay_storyboard import movement_narration, storyboard
from render_replay import page_intervals


def observation(step, lat, lon, stars, **kw):
    kw.setdefault("exposureSeconds",1)
    return dict(step=step, type="observation", t=300 * step, lat=lat, lon=lon, az=0, alt=50,
                radius=25, stars=stars, **kw)


class ReplayCitationsTest(unittest.TestCase):
    def test_pvp_movement_announces_the_actual_seat_in_action_order(self):
        roster={run:dict(agentName="巡天",harness="H",model="M",playerNumber=seat)
                for run,seat in (("first",1),("second",2))}
        def move(run,bearing,km):
            return observation(1,4,8,[],runId=run,move=dict(bearingDeg=bearing,distanceKm=km))
        steps=[move("second",45,12.5),move("first",-12.5,3),move("second",180,0)]
        pages,_=storyboard(dict(participants=roster,steps=steps,stationRule=dict(lat=4,lon=8)))
        spoken=[(p.actor,p.speech) for p in pages if p.heading=="观测站移动"]
        self.assertEqual([("second","2号向东北方向移动了12.5千米。"),("first","1号向北偏西12.5度方向移动了3千米。")],spoken)

    def test_spoken_order_pages_and_sky_identity(self):
        a = dict(ref="A", name="甲", az=0, alt=51, number="1.7")
        b = dict(ref="B", name="乙", az=179, alt=50, number="1.8")
        c = dict(ref="C", name="丙", az=1, alt=52, number="1.9")
        refs = [dict(step=1, mentions=terms, **star) for star,terms in ((b,["第1步的＃8"]),(c,[]),(a,["编号7","7号天体","序号7"]))]
        prefix = "我们先测量这颗星的亮度，再决定下一步。" * 15
        steps = [observation(1, 0, 10, [a, b, c], exposureSeconds=10),
                 observation(2, -10, -30, [dict(a, number="2.8", az=2)], exposureSeconds=30,
                             thought=prefix + "先看编号7，然后看第1步的＃8和7号天体。",
                             reason="复核序号7。", references=refs)]
        pages, _ = storyboard(dict(steps=steps, stationRule=dict(lat=0, lon=10)))
        pages = [p for p in pages if p.step == 2]
        self.assertEqual((pages[0].heading, pages[0].speaker, pages[0].speech),
                         ("观测站移动", "narrator", "观测者将观测站移动到了南纬10度，西经30度。"))
        self.assertTrue(all(p.heading != "引用回看" for p in pages))
        self.assertTrue(all(p.speaker == "observer" for p in pages[1:]))
        cues = [cue for page in pages for cue in page.cues]
        self.assertEqual([(c.focus.number, c.sky.step, c.focus.az) for c in cues],
                         [("1.7", 2, 2), ("1.8", 1, 179), ("1.7", 2, 2), ("1.7", 2, 2)])
        for page in pages:
            for cue in page.cues:
                self.assertTrue(page.speech[cue.offset:].startswith("第1轮第"))
        p = next(p for p in pages if len(p.cues) == 3)
        with TemporaryDirectory() as work, web_canvas(Path(work), MAP) as canvas:
            initial = canvas.camera(p.sky)
            intervals = list(page_intervals(p, [1, 2, 3], 150, 30, canvas))
        self.assertEqual([(a, b) for a, b, _ in intervals], [(0, 36), (36, 66), (66, 96), (96, 150)])
        self.assertTrue(all(view.camera.fov == initial.fov for _, _, view in intervals))
        self.assertEqual(intervals[1][2].camera, initial)
        self.assertEqual(intervals[2][2].camera.az, 179)
        self.assertEqual(intervals[2][2].sky.step, 1)
        self.assertTrue(all(view.exposure_ms == 40000 for _, _, view in intervals))

    def test_number_scope_is_the_preceding_exposure_even_on_a_new_observation(self):
        first = dict(ref="A", name="甲", number="1.3", az=2, alt=40)
        second = dict(ref="B", name="乙", number="2.3", az=8, alt=45)
        refs = [dict(step=i, mentions=[("第1步#3","编号3")[i-1]], **s) for i, s in enumerate((first, second), 1)]
        steps = [observation(1, 20, 25, [first]), observation(2, 20, 25, [second]),
                 observation(3, 20, 25, [], text="先看第1步#3，再复核编号3。", references=refs)]
        pages, _ = storyboard(dict(steps=steps))
        cues = [c for p in pages for c in p.cues]
        self.assertEqual([(c.focus.name, c.sky.step) for c in cues], [("甲", 1), ("乙", 2)])
        self.assertFalse(any(p.heading == "观测站移动" for p in pages))

    def test_round_ids_on_different_action_steps_have_distinct_spoken_cues(self):
        a = dict(ref="A", name="甲", number="1.10", az=12, alt=30)
        b = dict(ref="B", name="乙", number="2.10", az=80, alt=42)
        c = dict(ref="C", name="丙", number="2.1", az=1, alt=44)
        steps = [dict(type="note", step=1, text="开场。"), observation(2, 0, 10, [a]),
                 dict(type="note", step=3, text="视星等 2.10。"), observation(4, 0, 10, [b, c]),
                 dict(type="final", step=5, text="视星等 2.10。复核#2.10、第1.10号天体和编号2.1。",
                      references=[dict(step=2, mentions=["第1.10号天体"], **a), dict(step=4, mentions=["#2.10"], **b), dict(step=4, mentions=["编号2.1"], **c)])]
        pages, _ = storyboard(dict(steps=steps))
        page = next(p for p in pages if p.cues)
        self.assertEqual([("2.10", 4, "乙"), ("1.10", 2, "甲"), ("2.1", 4, "丙")],
                         [(c.focus.number, c.sky.step, c.focus.name) for c in page.cues])
        self.assertIn("星等 2.10", page.speech)
        self.assertIn("#2.10", "".join(page.lines))
        for cue, words in zip(page.cues, ["第2轮第10号", "第1轮第10号天体", "第2轮第1号"], strict=True):
            self.assertTrue(page.speech[cue.offset:].startswith(words))
        self.assertNotIn("号号", page.speech)
        self.assertNotIn("第第", page.speech)

    def test_surface_distance_precedes_coordinate_inference_and_only_observations_announce(self):
        steps = [observation(1, 0, 30, [], move=dict(bearingDeg=90, distanceKm=12.5)),
                 dict(type="note", step=2, text="继续测量。", lat=0, lon=30),
                 observation(3, 0, 30, [], move=dict(bearingDeg=90, distanceKm=0))]
        pages, _ = storyboard(dict(steps=steps, stationRule=dict(lat=0, lon=29)))
        self.assertEqual([p.speech for p in pages if p.heading == "观测站移动"],
                         ["观测者将观测站向正东方向移动了12.5千米。"])
        self.assertEqual(movement_narration(None, dict(move=dict(bearingDeg=-12.5, distanceKm=1))),
                         "观测者将观测站向北偏西12.5度方向移动了1千米。")
        self.assertIsNone(movement_narration((12, -0.1), dict(lat=12, lon=359.9)))
