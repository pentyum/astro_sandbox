import base64
from dataclasses import replace
from io import BytesIO
import unittest
from PIL import Image,ImageChops
from replay_overlay import MAP, PANEL, overlay, portrait_layer
from replay_storyboard import Page


class PortraitTest(unittest.TestCase):
    def test_top_three_quarters_bottom_right_and_observer_only(self):
        source=Image.new("RGBA",(100,200),(255,0,0,255))
        source.paste((0,0,255,255),(0,150,100,200))
        data=BytesIO()
        source.save(data,"PNG")
        layer=portrait_layer(base64.b64encode(data.getvalue()))
        self.assertEqual(layer.getchannel("B").getextrema(),(0,0))
        l,t,r,b=layer.getbbox()
        self.assertEqual(layer.size,PANEL[2:])
        self.assertAlmostEqual((r-l)/PANEL[2],.7,delta=.01)
        self.assertAlmostEqual((b-t)/(r-l),1.5,delta=.02)
        self.assertEqual(layer.getchannel("A").getextrema(),(0,round(.3*255)))
        page=Page(1,1,"observation","思路",["测试"],"测试",None)
        sky=Image.new("RGB",MAP)
        def compare(p):
            a=overlay(p,{},1,0,1,sky)
            b=overlay(p,{"portraitLayer":layer},1,0,1,sky)
            return ImageChops.difference(a,b).getbbox()
        box=compare(page)
        self.assertGreaterEqual(box[0],PANEL[0]);self.assertGreaterEqual(box[1],PANEL[1])
        self.assertIsNone(compare(replace(page,speaker="narrator",heading="观测站移动")))
        self.assertIsNone(compare(replace(page,speaker="narrator",kind="opening",heading="本局规则")))
