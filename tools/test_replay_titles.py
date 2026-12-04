import unittest
from render_replay import model_icon, observation_time, opening_pages, rule_narration


class ReplayTitleTest(unittest.TestCase):
    def test_observation_time(self):
        for value, expected in ((0,"0 秒"),(.012,"12 毫秒"),(.0002,"不足 1 毫秒"),
                                (59.9997,"1 分钟"),(-7200,"−2 小时"),(90061.25,"1 天 1 小时 1 分钟 1.25 秒"),
                                (None,"—")):
            self.assertEqual(observation_time(value), expected)

    def test_family_logo_and_unknown_model_fallback(self):
        self.assertEqual(model_icon("glm","A").tobytes(),model_icon("zai","B").tobytes())
        self.assertNotEqual(model_icon("openai","some model").tobytes(),model_icon("unknown","some model").tobytes())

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
