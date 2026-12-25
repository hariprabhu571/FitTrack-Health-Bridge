import pathlib
import tempfile
import unittest
import xml.etree.ElementTree as ET
from capture_readability_pages import bounds, visible_bounds, overlap_fraction, hierarchy_diagnostics, png_size, PROFILES


class ReadabilityGeometryTest(unittest.TestCase):
    def test_bounds_and_visibility(self):
        self.assertEqual((1,2,30,40),bounds(ET.fromstring('<node bounds="[1,2][30,40]"/>')))
        self.assertIsNone(bounds(ET.fromstring('<node bounds="bad"/>')))
        self.assertFalse(visible_bounds((1,2,1,40),(1080,2340)))
        self.assertFalse(visible_bounds((1,2,1081,40),(1080,2340)))
        self.assertTrue(visible_bounds((1,2,30,40),(1080,2340)))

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
