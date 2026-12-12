import unittest
from replay_style import font
from replay_overlay import exposure_caption, model_icon, observation_time, schedule_time
from replay_storyboard import opening_pages, rule_narration, storyboard


class ReplayTitleTest(unittest.TestCase):
    def test_mixed_subtitles_use_the_same_font_advances_for_drawing_and_wrapping(self):
        face = font(23)
        text = "方位角 2.10°，Gaia DR3"
        runs = list(face.runs(text))
        self.assertEqual("".join(run for _,run in runs), text)
        self.assertIs(runs[0][0], face.chinese)
        self.assertEqual(runs[-1][0].getname()[0], "Saira")
        self.assertEqual(face.getlength("11.11"), face.getlength("88.88"))
        measured = sum(f.getlength(run, features=["tnum"]) for f, run in runs)
        self.assertEqual(measured, face.getlength(text))
        self.assertAlmostEqual(face.mask(text)[0].width, measured, delta=3)

    def test_observation_time(self):
        for value, expected in ((0,"0 秒"),(.012,"12 毫秒"),(.0002,"不足 1 毫秒"),
                                (59.9997,"1 分钟"),(-7200,"−2 小时"),(90061.25,"1 天 1 小时 1 分钟 1.25 秒"),
                                (None,"—")):
            self.assertEqual(observation_time(value), expected)

    def test_scheduling_clock_shows_completed_seconds_and_accumulates_hours(self):
        for t,label in ((None,"—"),(0,"00:00:00"),(60003.999,"16:40:03"),(86400,"24:00:00"),(360001,"100:00:01")):
            self.assertEqual(schedule_time(t),label)

    def test_player_badge_changes_only_the_lower_right_of_the_icon(self):
        base=model_icon("openai","GPT")
        one=model_icon("openai","GPT",1)
        two=model_icon("openai","GPT",2)
        self.assertEqual(base.crop((0,0,48,28)).tobytes(),one.crop((0,0,48,28)).tobytes())
        self.assertNotEqual(one.crop((24,28,48,48)).tobytes(),two.crop((24,28,48,48)).tobytes())
        self.assertEqual(base.tobytes(),model_icon("openai","GPT").tobytes())

    def test_elapsed_exposure_is_per_observation_even_with_several_pages_or_an_older_sky(self):
        obs = {"type":"observation","stars":[]}
        steps = [dict(obs, step=1, exposureSeconds=1), dict(obs, step=2, exposureSeconds="0.125", thought="很长的观测记录。" * 60),
                 {"step":3,"type":"note","text":"复核。"},dict(obs, step=4, t=-500, exposureSeconds="60.250"),
                 {"step":5,"type":"final","text":"完成。"}]
        pages, _ = storyboard({"steps":steps})
        expected = {0:"累计曝光  0 秒", 1:"累计曝光  1 秒",
                    2:"累计曝光  1.125 秒", 3:"累计曝光  1.125 秒",
                    4:"累计曝光  1 分钟 1.375 秒", 5:"累计曝光  1 分钟 1.375 秒"}
        self.assertGreater(sum(p.step==2 for p in pages),1)
        for p in pages:
            self.assertEqual(exposure_caption(p),expected[p.step])

    def test_family_logo_and_unknown_model_fallback(self):
        self.assertEqual(model_icon("glm","A").tobytes(),model_icon("zai","B").tobytes())
        self.assertNotEqual(model_icon("openai","some model").tobytes(),model_icon("unknown","some model").tobytes())

    def test_management_narration_reads_unlimited_and_legacy_finite_rules(self):
        unlimited = rule_narration({"management":{"fundingMode":"unlimited","buildCost":500}})
        self.assertIn("无限经费", unlimited)
        self.assertIn("累计支出", unlimited)
        legacy = rule_narration({"management":{"budget":7500,"buildCost":500}})
        self.assertIn("初始经费为7500", legacy)

    def test_saved_rules_are_spoken_in_order_using_narrator(self):
        rules = {"movementMode":"surface", "allowWebSearch":False,"timeForwardOnly":False,
                 "allowDaylightObservation":False, "revealLandingScope":False,"revealStartCoordinates":True,
                 "photometricNoise":True,"fluxNoisePercent":3.5,
                 "landingScope":{"area":"extra","target":"moon","realOnly":False,"catalogueStarsOnly":True}}
        pages = opening_pages({"harness":"测试环境","model":"模型","stationRule":rules}, None)
        spoken = "".join(p.speech for p in pages)
        self.assertTrue(all(p.speaker=="narrator" for p in pages))
        self.assertLess(spoken.index("测试环境"),spoken.index("本局规则"))
        for fragment in ("太阳系外","随机生成的卫星","观测星表","地表距离","隐藏开局范围","公开起始经纬度",
                         "前进或后退","禁止联网搜索","被完全遮住","启用随机测光误差","百分之3.5"):
            self.assertIn(fragment,spoken)
        self.assertNotIn("允许联网搜索",rule_narration({}))
