"""Synthetic negative/positive cases for the full unmasked reset oracle."""
import unittest
from workout_render_oracle import assert_same_paused_fit, meaningful_channel_changes

W,H=160,200
BG=bytes((26,36,48,255))


def image(pose=0,dx=0,dy=0,scale=1):
    out=bytearray(BG*(W*H))
    def rect(x,y,w,h,color):
        for yy in range(y,y+h):
            for xx in range(x,x+w):
                i=((yy*scale+dy)*W+(xx*scale+dx))*4
                for sy in range(scale):
                    for sx in range(scale):
                        j=i+(sy*W+sx)*4;out[j:j+4]=color
    # Asymmetric high-contrast fixture loosely resembles an exercise bench.
    rect(28,20,3,80,b"\x98\x98\x98\xff")
    rect(116,20,3,80,b"\x98\x98\x98\xff")
    rect(30,90,90,6,b"\xa0\xa0\xa0\xff")
    rect(42,96,5,36,b"\xb2\xb2\xb2\xff")
    rect(105,96,5,30,b"\x95\x95\x95\xff")
    rect(53,69,46,20,b"\xd0\x55\x36\xff")
    rect(65,47+pose,7,25-pose,b"\xd0\xac\x80\xff")
    rect(50,42+pose,65,5,b"\xd4\xd4\xd4\xff")
    rect(50,33+pose,12,22,b"\x86\x86\x86\xff")
    return bytes(out)


class ResetOracleTest(unittest.TestCase):
    def test_exact_and_sparse_quantization_pass(self):
        fit=image()
        self.assertEqual(0,assert_same_paused_fit(fit,fit,W,H)["raw_changed"])
        rounded=bytearray(fit)
        for i in range(22000,22200,4):rounded[i]+=1
        rounded[44000]+=4
        m=assert_same_paused_fit(fit,bytes(rounded),W,H)
        self.assertEqual(51,m["raw_changed"]);self.assertEqual(4,m["max_delta"])
        self.assertEqual(0,meaningful_channel_changes(fit,rounded))

    def test_one_pixel_translation_does_not_pass(self):
        fit=image();shift=image(dx=1)
        with self.assertRaises(AssertionError):assert_same_paused_fit(fit,shift,W,H)
        self.assertGreater(meaningful_channel_changes(fit,shift),0)
        with self.assertRaises(AssertionError):assert_same_paused_fit(fit,image(dy=-1),W,H)

    def test_wrong_pose_even_same_outer_bounding_box_fails(self):
        with self.assertRaises(AssertionError):assert_same_paused_fit(image(),image(pose=8),W,H)

    def test_wrong_scale_fails(self):
        fit=image()
        # Nonuniform crop/rescale fixture moves actual colored pixels.
        zoom=bytearray(BG*(W*H))
        for y in range(H):
            for x in range(W):
                sx=int((x-W/2)/1.25+W/2);sy=int((y-H/2)/1.25+H/2)
                if 0<=sx<W and 0<=sy<H:
                    zoom[(y*W+x)*4:(y*W+x+1)*4]=fit[(sy*W+sx)*4:(sy*W+sx+1)*4]
        with self.assertRaises(AssertionError):assert_same_paused_fit(fit,zoom,W,H)

    def test_registration_rejects_small_color_legal_internal_shift(self):
        def low_contrast(dx):
            out=bytearray(BG*(W*H))
            # Fixed outer anchor pixels give exact same foreground bbox.
            for x,y in ((10,10),(150,10),(10,190),(150,190)):
                out[(y*W+x)*4:(y*W+x+1)*4]=bytes((100,36,48,255))
            for y in range(45,145):
                for x in range(30,130):
                    out[(y*W+x)*4]=33 # stage red +7; below geometry cutoff
                for x in range(45+dx,105+dx):
                    out[(y*W+x)*4]=35 # stage red +9; strong foreground
            return bytes(out)
        a,b=low_contrast(0),low_contrast(1)
        self.assertEqual(0,meaningful_channel_changes(a,b))
        with self.assertRaisesRegex(AssertionError,"registration"):
            assert_same_paused_fit(a,b,W,H)

    def test_single_large_channel_error_fails(self):
        fit=image();bad=bytearray(fit);bad[12000]+=5
        with self.assertRaises(AssertionError):assert_same_paused_fit(fit,bad,W,H)

    def test_broad_small_color_error_fails(self):
        fit=image();bad=bytearray(fit)
        for i in range(0,len(bad),4):bad[i]+=1
        with self.assertRaises(AssertionError):assert_same_paused_fit(fit,bad,W,H)

    def test_alpha_change_and_empty_guide_fail(self):
        fit=image();bad=bytearray(fit);bad[12003]-=1
        with self.assertRaises(AssertionError):assert_same_paused_fit(fit,bad,W,H)
        blank=BG*(W*H)
        with self.assertRaises(AssertionError):assert_same_paused_fit(blank,blank,W,H)


if __name__=="__main__":
    unittest.main()
