"""Lossless framebuffer transport tests, including malformed input rejection."""
import binascii
import struct
import unittest
import zlib
from framebuffer_png import decode_png_rgba, PNGTransportError

SIG=b"\x89PNG\r\n\x1a\n"


def chunk(kind,data):
    return struct.pack(">I",len(data))+kind+data+struct.pack(">I",binascii.crc32(kind+data)&0xffffffff)


def paeth(a,b,c):
    p=a+b-c
    da,db,dc=abs(p-a),abs(p-b),abs(p-c)
    return a if da<=db and da<=dc else b if db<=dc else c


def fixture(color=6, width=3, height=5):
    channels=4 if color==6 else 3
    rows=[bytes((r*47+x*19+3)%256 for x in range(width*channels)) for r in range(height)]
    scanlines=[]
    prior=bytes(width*channels)
    for r,row in enumerate(rows):
        method=r%5
        encoded=bytearray()
        for x,v in enumerate(row):
            a=row[x-channels] if x>=channels else 0
            b=prior[x]
            c=prior[x-channels] if x>=channels else 0
            predictor=(0,a,b,(a+b)//2,paeth(a,b,c))[method]
            encoded.append((v-predictor)&255)
        scanlines.append(bytes([method])+bytes(encoded))
        prior=row
    return rows,b"".join(scanlines)


def png(scanlines,color=6,width=3,height=5,extra=b"",compressed=None):
    ihdr=chunk(b"IHDR",struct.pack(">IIBBBBB",width,height,8,color,0,0,0))
    stream=zlib.compress(scanlines) if compressed is None else compressed
    # Multiple consecutive IDAT chunks are valid and must decode identically.
    split=len(stream)//2
    return SIG+ihdr+chunk(b"IDAT",stream[:split])+chunk(b"IDAT",stream[split:])+extra+chunk(b"IEND",b"")


class FramebufferPNGTest(unittest.TestCase):
    def test_all_five_filters_and_actual_alpha(self):
        rows,data=fixture()
        rgba,w,h=decode_png_rgba(png(data),(3,5))
        self.assertEqual((w,h),(3,5))
        self.assertEqual(rgba,b"".join(rows))

    def test_rgb_has_opaque_alpha_without_color_conversion(self):
        rows,data=fixture(color=2)
        rgba,w,h=decode_png_rgba(png(data,color=2),(3,5))
        expected=b"".join(row[x:x+3]+b"\xff" for row in rows for x in range(0,len(row),3))
        self.assertEqual(rgba,expected)

    def test_reject_actual_dimension_mismatch(self):
        _,data=fixture()
        with self.assertRaisesRegex(PNGTransportError,"dimensions"):
            decode_png_rgba(png(data),(4,5))

    def test_reject_chunk_crc_corruption(self):
        _,data=fixture()
        image=bytearray(png(data))
        image[45]^=1
        with self.assertRaisesRegex(PNGTransportError,"CRC"):
            decode_png_rgba(bytes(image))

    def test_reject_truncated_payload(self):
        _,data=fixture()
        image=png(data)
        for broken in (image[:5],image[:43],image[:-1],image[:-12],image+b"x"):
            with self.subTest(length=len(broken)),self.assertRaises(PNGTransportError):
                decode_png_rgba(broken)

    def test_reject_truncated_and_oversized_decompressed_stream(self):
        _,data=fixture()
        for bad in (data[:-1],data+b"x"):
            with self.subTest(length=len(bad)),self.assertRaisesRegex(PNGTransportError,"stream"):
                decode_png_rgba(png(bad))
        with self.assertRaisesRegex(PNGTransportError,"stream"):
            decode_png_rgba(png(data,compressed=zlib.compress(data)[:-1]))
        with self.assertRaisesRegex(PNGTransportError,"stream"):
            decode_png_rgba(png(data,compressed=zlib.compress(data)+zlib.compress(b"extra")))

    def test_reject_invalid_filter_and_unknown_critical_chunk(self):
        _,data=fixture()
        with self.assertRaisesRegex(PNGTransportError,"scanline filter"):
            decode_png_rgba(png(bytes([5])+data[1:]))
        with self.assertRaisesRegex(PNGTransportError,"critical"):
            decode_png_rgba(png(data,extra=chunk(b"ABCD",b"")))

    def test_reject_unsupported_bitmap_format(self):
        _,data=fixture()
        with self.assertRaisesRegex(PNGTransportError,"format"):
            decode_png_rgba(png(data,color=3))


if __name__=="__main__":
    unittest.main()
