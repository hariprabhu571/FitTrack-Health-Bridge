"""Strict, lossless Android screencap PNG transport to an RGBA framebuffer.

No color profiles, masks, resizing, interpolation, or filtering are applied by
the test. Android's PNG encoder preserves the same framebuffer channel bytes
as raw screencap, while avoiding multi-megabyte uncompressed ADB transfers.
The PNG's own lossless scanline filters are only decoded, never image filters.
"""
import binascii
import io
import struct
import zlib


class PNGTransportError(ValueError):
    """An unusable or incomplete framebuffer transport, never a UI mismatch."""


def _check(condition, reason):
    if not condition:
        raise PNGTransportError(reason)


def decode_png_rgba(payload, expected_size=None):
    """Return complete RGBA pixel bytes and actual width/height, or reject.

    Validate all chunk CRCs, structure, decompressed scanlines and decoded
    dimensions. Android emits noninterlaced 8-bit RGB/RGBA. RGB has implicit
    opaque alpha. Do not invoke color-management conversion.
    """
    _check(payload.startswith(b"\x89PNG\r\n\x1a\n"), "Invalid PNG signature")
    offset=8
    width=height=channels=0
    idat=[]
    after_idat=False
    saw_end=False
    while offset<len(payload):
        _check(len(payload)-offset>=12, "Truncated PNG chunk header")
        length,kind=struct.unpack_from(">I4s",payload,offset)
        end=offset+12+length
        _check(end<=len(payload), "Truncated PNG chunk payload")
        data=payload[offset+8:offset+8+length]
        crc=struct.unpack_from(">I",payload,offset+8+length)[0]
        _check(binascii.crc32(kind+data)&0xffffffff==crc, "PNG chunk CRC mismatch")
        _check(all(65<=c<=90 or 97<=c<=122 for c in kind), "Invalid PNG chunk type")
        if offset==8:
            _check(kind==b"IHDR" and length==13, "Missing/invalid PNG IHDR")
            width,height,depth,color,compression,filter_method,interlace=struct.unpack(">IIBBBBB",data)
            _check(0<width<=4096 and 0<height<=4096, "Invalid PNG framebuffer dimensions")
            _check(expected_size is None or (width,height)==expected_size,
                   "PNG framebuffer dimensions do not match Android display")
            _check(depth==8 and color in (2,6) and compression==filter_method==interlace==0,
                   "Unsupported Android framebuffer PNG format")
            channels=4 if color==6 else 3
        else:
            _check(kind!=b"IHDR", "Duplicate PNG IHDR")
            if kind==b"IDAT":
                _check(not after_idat, "Nonconsecutive PNG image-data chunks")
                idat.append(data)
            elif kind==b"IEND":
                _check(length==0 and bool(idat) and end==len(payload), "Invalid PNG IEND or trailing bytes")
                saw_end=True
            else:
                if idat:
                    after_idat=True
                _check(kind!=b"tRNS", "Unexpected RGB transparency metadata")
                _check(kind[0]>=97 or kind==b"PLTE", "Unknown critical PNG chunk")
        offset=end
        if saw_end:
            break
    _check(saw_end and bool(idat), "Missing PNG IEND/image data")
    stride=width*channels+1
    expected_length=stride*height
    try:
        stream=zlib.decompressobj()
        scanlines=stream.decompress(b"".join(idat),expected_length+1)
    except zlib.error as exc:
        raise PNGTransportError("Invalid PNG image-data stream") from exc
    _check(stream.eof and not stream.unused_data and not stream.unconsumed_tail
           and len(scanlines)==expected_length, "Incomplete/oversized PNG image-data stream")
    _check(all(marker<=4 for marker in scanlines[::stride]), "Invalid PNG scanline filter")
    # Pillow is pinned by the same dependency list as artwork preprocessing.
    # Lazy import: reference/readability callers which only store PNG evidence
    # do not require a decoder or extra dependency installation.
    from PIL import Image
    try:
        with Image.open(io.BytesIO(payload),formats=["PNG"]) as image:
            _check(image.size==(width,height), "Decoded PNG dimensions differ from IHDR")
            _check(image.mode==("RGBA" if channels==4 else "RGB"), "Unexpected decoded PNG channel format")
            image.load()
            rgba=image.tobytes() if channels==4 else image.convert("RGBA").tobytes()
    except (OSError, SyntaxError) as exc:
        raise PNGTransportError("Could not losslessly decode PNG framebuffer") from exc
    _check(len(rgba)==width*height*4, "Incomplete decoded RGBA framebuffer")
    return rgba,width,height
