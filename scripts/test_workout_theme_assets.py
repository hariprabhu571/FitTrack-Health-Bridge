"""Fast deterministic regressions for the actual preprocessing primitives."""
import hashlib
from io import BytesIO
import unittest
import numpy as np
from PIL import Image,ImageDraw
from theme_workout_assets import conservative,convert_bytes,runtime_fingerprint
from verify_workout_apk import animation_info,verify_media

def animation(border="white"):
    frames=[]
    for x in (20,35,48):
        im=Image.new("RGB",(256,192),border)
        d=ImageDraw.Draw(im)
        d.rectangle((x,30,x+100,160),fill="white",outline="#454545",width=4)
        d.rectangle((x+25,60,x+75,90),fill="#ef7040")
        frames.append(im)
    b=BytesIO()
    frames[0].save(b,"WEBP",save_all=True,append_images=frames[1:],duration=[120,180,240],loop=2,lossless=True)
    raw=b.getvalue()
    return raw,{"sha256":hashlib.sha256(raw).hexdigest(),"size":len(raw)}

class ThemeAssetTests(unittest.TestCase):
    def test_pinned_transform_environment(self):
        self.assertEqual(len(runtime_fingerprint()),64)
    def test_enclosed_white_foreground_is_not_removed(self):
        rgb=np.full((192,256,3),254,dtype=np.uint8)
        rgb[30:160,40:160]=80
        rgb[35:155,45:155]=254
        rgb[60:90,65:120]=[245,110,60]
        a,reason=conservative(rgb.astype(np.float32),rgb.min(2).astype(np.float32),rgb.max(2).astype(np.float32)-rgb.min(2).astype(np.float32))
        self.assertIsNone(reason)
        self.assertEqual(a[5,5],0)
        self.assertEqual(a[50,60],1) # pale enclosed anatomy/equipment
        self.assertEqual(a[75,80],1) # actual colored muscle highlight
    def test_weak_white_outline_returns_safe_fallback(self):
        rgb=np.full((192,256,3),254,dtype=np.uint8)
        rgb[30:160,40:160]=230
        rgb[35:155,45:155]=254
        rgb[60:90,65:120]=[245,110,60]
        a,reason=conservative(rgb.astype(np.float32),rgb.min(2).astype(np.float32),rgb.max(2).astype(np.float32)-rgb.min(2).astype(np.float32))
        self.assertIsNone(a)
        self.assertEqual(reason,"weak-outline-ambiguity")
    def test_true_animation_duration_loop_and_protected_pixels(self):
        original,pin=animation()
        out,entry=convert_bytes("media/test-synthetic.webp",original,pin)
        self.assertEqual(animation_info(out),animation_info(original))
        self.assertEqual(entry["mode"],"themed")
        im=Image.open(BytesIO(out));im.seek(0)
        self.assertEqual(im.convert("RGBA").getpixel((5,5))[3],0)
        self.assertEqual(im.convert("RGBA").getpixel((40,50))[3],255)
        self.assertEqual(im.convert("RGBA").getpixel((65,75))[3],255)
    def test_ambiguous_background_falls_back_byte_exact(self):
        original,pin=animation(border="#57687a")
        out,entry=convert_bytes("media/test-synthetic.webp",original,pin)
        self.assertEqual(out,original)
        self.assertEqual(entry["mode"],"original")
        self.assertTrue(entry["reason"])
    def test_modified_source_never_converts(self):
        original,pin=animation()
        with self.assertRaises(AssertionError): convert_bytes("media/test-synthetic.webp",original[:-1],pin)

if __name__=="__main__":unittest.main()
