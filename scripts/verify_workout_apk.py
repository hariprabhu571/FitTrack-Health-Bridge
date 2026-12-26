#!/usr/bin/env python3
"""Verify the actual APK, not just generated workout assets, before release."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import zipfile

COMMIT = "02e4fd1a676455a4a7624d8d2d96cb8e2fd59e70"
COUNT = 1157
WEBP_BYTES = 149702044
CATALOG_SHA256 = "a7f5c437213e9c5da15e26324d7b82dec7e6f2d94d8a475485ad3831d961ed77"
LICENSE_SHA256 = "9ba9550ad48438d0836ddab3da480b3b69ffa0aac7b7878b5a0039e7ab429411"
ATTRIBUTION_SHA256 = "c3dd933f2d02c2937395d9ee68aaf47936a38e204a3f444cd9c0fcba5549e6a3"
MANIFEST_PATH = Path(__file__).with_name("workout_media_manifest.json")
PREFIX = "assets/workout/"

if not __debug__:
    raise RuntimeError("Workout integrity verification requires Python assertions enabled")

def sha256(data):
    return hashlib.sha256(data).hexdigest()

def load_manifest():
    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    assert len(manifest) == COUNT
    assert sum(x["size"] for x in manifest.values()) == WEBP_BYTES
    return manifest

def verify_webp(data):
    if len(data) < 12 or data[:4] != b"RIFF" or data[8:12] != b"WEBP" or struct.unpack_from("<I", data, 4)[0] + 8 != len(data):
        return False
    i = 12
    anim = False
    frames = 0
    while i+8 <= len(data):
        kind, n = data[i:i+4], struct.unpack_from("<I", data, i+4)[0]
        if i+8+n > len(data):
            return False
        anim |= kind == b"ANIM"
        frames += kind == b"ANMF"
        i += 8+n+(n%2)
    return i == len(data) and anim and frames >= 2

def verify_media(name, data, manifest):
    expected = manifest.get(name)
    assert expected is not None, f"Unknown pinned animation {name}"
    assert len(data) == expected["size"], f"Size mismatch: {name}"
    assert sha256(data) == expected["sha256"], f"SHA256 mismatch: {name}"
    assert verify_webp(data), f"Missing valid WebP animation: {name}"

def verify_catalog(data, manifest):
    assert sha256(data) == CATALOG_SHA256, "Pinned combined catalog SHA256 mismatch"
    catalog = json.loads(data)
    assert catalog["commit"] == COMMIT and catalog["license"] == "CC-BY-4.0"
    ids = [r["id"] for r in catalog["exercises"]]
    assert len(ids) == len(set(ids)) == COUNT
    assert {f"media/{i}.webp" for i in ids} == set(manifest)

def verify_apk(apk):
    manifest = load_manifest()
    with zipfile.ZipFile(apk) as z:
        names = [i.filename for i in z.infolist() if not i.is_dir() and i.filename.startswith(PREFIX)]
        expected = {PREFIX+n for n in manifest} | {PREFIX+"catalog.json",PREFIX+"LICENSE",PREFIX+"attribution.txt"}
        assert len(names) == len(set(names)), "Duplicate APK workout asset entries"
        assert set(names)==expected, ("Unexpected or missing workout assets", sorted(set(names)-expected)[:10], sorted(expected-set(names))[:10])
        verify_catalog(z.read(PREFIX+"catalog.json"),manifest)
        assert sha256(z.read(PREFIX+"LICENSE")) == LICENSE_SHA256, "Missing/modified upstream CC BY license"
        assert sha256(z.read(PREFIX+"attribution.txt")) == ATTRIBUTION_SHA256, "Missing/modified dataset attribution"
        for name in manifest:
            info = z.getinfo(PREFIX+name)
            assert info.compress_type == zipfile.ZIP_STORED, f"Animation unnecessarily ZIP-compressed: {name}"
            assert info.file_size == manifest[name]["size"], f"Unexpected packaged length: {name}"
            verify_media(name,z.read(info),manifest)
    # Prototype bound detects accidental duplication of the entire ~150 MB pack;
    # future 10–20 MB APK / 60–70 MB installed footprint is a separate goal.
    size = apk.stat().st_size
    assert WEBP_BYTES < size <= 200_000_000, f"Unexpected full-catalog APK size: {size:,} bytes"
    print(f"Verified APK contains exactly {COUNT} unmodified multi-frame animations ({WEBP_BYTES:,} bytes), local catalog and license.")
    print(f"APK size: {size:,} bytes ({size/1e6:.2f} MB); no runtime extraction required.")

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("apk",type=Path)
    verify_apk(parser.parse_args().apk)
