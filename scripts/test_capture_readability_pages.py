import pathlib
import tempfile
import unittest
import xml.etree.ElementTree as ET
from capture_readability_pages import bounds, visible_bounds, overlap_fraction, hierarchy_diagnostics, png_size, PROFILES
from unittest.mock import patch
import capture_ui as ui


class ReadabilityGeometryTest(unittest.TestCase):
    def test_bounds_and_visibility(self):
        self.assertEqual((1,2,30,40),bounds(ET.fromstring('<node bounds="[1,2][30,40]"/>')))
        self.assertIsNone(bounds(ET.fromstring('<node bounds="bad"/>')))
        self.assertFalse(visible_bounds((1,2,1,40),(1080,2340)))
        self.assertFalse(visible_bounds((1,2,1081,40),(1080,2340)))
        self.assertTrue(visible_bounds((1,2,30,40),(1080,2340)))

    def test_offscreen_clipped_label_requires_scroll(self):
        before=ET.fromstring('<hierarchy><node text="List of Habits" bounds="[69,2265][706,2067]"/></hierarchy>')
        after=ET.fromstring('<hierarchy><node text="List of Habits" bounds="[69,2265][706,2067]"/><node text="List of Habits" bounds="[69,800][706,890]"/></hierarchy>')
        self.assertIsNone(ui.visible_match(before,"List of Habits",size=(1080,2340)))
        self.assertEqual("[69,800][706,890]",ui.visible_match(after,"List of Habits",size=(1080,2340)).get("bounds"))
        with patch.object(ui,"shell") as swipe,patch.object(ui,"wait_ui",return_value=after):
            self.assertIs(after,ui.scroll_until(before,"List of Habits",attempts=2))
            swipe.assert_called_once()
        with patch.object(ui,"shell") as swipe,patch.object(ui,"wait_ui",return_value=before):
            with self.assertRaisesRegex(AssertionError,"Expected visible UI bounds"):
                ui.scroll_until(before,"List of Habits",attempts=2)
            self.assertEqual(2,swipe.call_count)

    def test_independent_text_overlap_and_small_targets_are_warnings(self):
        self.assertEqual(.5,overlap_fraction((0,0,10,10),(5,0,15,10)))
        root=ET.fromstring('<hierarchy><node package="com.fittrack.healthbridge"><node package="com.fittrack.healthbridge" text="A" bounds="[1,2][101,102]"/><node package="com.fittrack.healthbridge" text="B" bounds="[30,40][130,140]"/><node package="com.fittrack.healthbridge" text="Save" bounds="[200,300][300,400]" clickable="true" enabled="true"/></node></hierarchy>')
        warnings=hierarchy_diagnostics(root,PROFILES["large-text"])
        self.assertEqual({"sibling-text-bounds-overlap","small-visible-action-bounds"},{w["kind"] for w in warnings})

    def test_png_header_dimensions(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d)/"capture.png"
            p.write_bytes(b"\x89PNG\r\n\x1a\n"+b"\x00\x00\x00\rIHDR"+(1080).to_bytes(4,"big")+(2340).to_bytes(4,"big"))
            self.assertEqual((1080,2340),png_size(p))
            p.write_bytes(b"invalid")
            with self.assertRaises(AssertionError):png_size(p)


if __name__=="__main__":
    unittest.main()
