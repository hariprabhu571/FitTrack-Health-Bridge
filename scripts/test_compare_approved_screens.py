import unittest
import xml.etree.ElementTree as ET
from PIL import Image, ImageDraw
from compare_approved_screens import WIDTH, HEIGHT, compare, keep_mask, THRESHOLDS, PACKAGE


class VisualAcceptanceTest(unittest.TestCase):
    def setUp(self):
        self.xml=ET.fromstring(f'<hierarchy><node package="{PACKAGE}" text="90.0 kg" bounds="[100,100][280,170]" /></hierarchy>')
        self.reference=Image.new("RGB",(WIDTH,HEIGHT),(15,20,25))
        ImageDraw.Draw(self.reference).rectangle((100,100,400,300),fill=(100,190,230))

    def test_identical(self):
        keep,_=keep_mask([],self.xml)
        metrics,_,_=compare(self.reference,self.reference,keep)
        for k in THRESHOLDS:
            self.assertEqual(0,metrics[k])

    def test_system_exclusion_does_not_hide_app_header_or_nav(self):
        candidate=self.reference.copy()
        draw=ImageDraw.Draw(candidate)
        draw.rectangle((0,0,1079,79),fill=(255,255,255))
        draw.rectangle((0,2296,1079,2339),fill=(255,255,255))
        keep,_=keep_mask([],self.xml)
        self.assertEqual(0,compare(self.reference,candidate,keep)[0]["changed_pixels_pct"])
        draw.rectangle((0,80,1079,150),fill=(255,255,255))
        self.assertGreater(compare(self.reference,candidate,keep)[0]["changed_pixels_pct"],1)

    def test_owner_approved_five_percent_changed_pixel_threshold(self):
        # Keep all other visual thresholds intact; changed-pixel tolerance only.
        self.assertEqual(5.0, THRESHOLDS["changed_pixels_pct"])
        self.assertEqual(2.5, THRESHOLDS["mean_absolute_rgb"])
        self.assertEqual(3.0, THRESHOLDS["unmatched_edge_pct"])
        self.assertEqual(12.0, THRESHOLDS["worst_tile_changed_pct"])
        keep,_=keep_mask([],self.xml)
        for rows, expected in ((88, True),(133, False)):
            candidate=self.reference.copy()
            ImageDraw.Draw(candidate).rectangle((0,500,1079,499+rows),fill=(40,45,50))
            metrics,_,_=compare(self.reference,candidate,keep)
            self.assertEqual(expected, metrics["changed_pixels_pct"]<=THRESHOLDS["changed_pixels_pct"])

    def test_shift_fails(self):
        candidate=Image.new("RGB",(WIDTH,HEIGHT),(15,20,25))
        ImageDraw.Draw(candidate).rectangle((150,150,450,350),fill=(100,190,230))
        metrics,_,_=compare(self.reference,candidate,keep_mask([],self.xml)[0])
        self.assertTrue(any(metrics[k]>v for k,v in THRESHOLDS.items()))

    def test_dynamic_mask_requires_exact_value_bounds(self):
        good={"rect":[120,120,210,150],"actual_text":"90.0 kg","reference_text":"89.6 kg"}
        keep,used=keep_mask([good],self.xml)
        self.assertFalse(keep[130,150])
        self.assertEqual(1,len(used))
        for bad in ({**good,"rect":[100,100,400,300]}, {**good,"actual_text":"90.5 kg"}, {**good,"reference_text":"Timeline"}, {**good,"rect":[0,0,1080,2340]}):
            with self.assertRaises(ValueError):keep_mask([bad],self.xml)


if __name__ == '__main__':
    unittest.main()
