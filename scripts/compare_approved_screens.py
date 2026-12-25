#!/usr/bin/env python3
"""Fail-closed visual comparison of actual dark signed APK evidence to approved boards.

No alignment, cropping, warping, or template substitution. Evidence and mask
coordinates remain on the exact 1080×2340 device canvas. See visual protocol.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

WIDTH, HEIGHT = 1080, 2340
PACKAGE = "com.fittrack.healthbridge"
SYSTEM_BARS = ((0, 0, WIDTH, 80), (0, 2296, WIDTH, HEIGHT))
# Intentionally stringent and fixed; lossy approved WebP is calibrated separately.
THRESHOLDS = {
    "mean_absolute_rgb": 2.5,
    "changed_pixels_pct": 5.0,
    "unmatched_edge_pct": 3.0,
    "worst_tile_changed_pct": 12.0,
}
DYNAMIC_VALUE = re.compile(
    r"(?i)^(?:[+−\-↑↓ ]*\d[\d,.:/]*(?:\s*\d[\d,.:/]*)*\s*(?:kg|lb|cm|mm|kcal|ml|l|g|%|pp|steps|h|min|hr|s|days?|nights?)?"
    r"|(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)[a-z]*,?\s+\d{1,2}\s+[A-Z][a-z]{2,8}(?:\s+\d{4})?"
    r"|\d{1,2}\s+[A-Z][a-z]{2,8}(?:\s+\d{4})?"
    r"|\d{1,2}:\d{2}(?:\s*[AP]M)?)$"
)


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def load_rgb(path):
    with Image.open(path) as image:
        if image.size != (WIDTH, HEIGHT):
            raise ValueError(f"{path.name}: viewport {image.size} is not {WIDTH}×{HEIGHT}; do not stretch or crop")
        return image.convert("RGB")


def hierarchy(path):
    root = ET.parse(path).getroot()
    top = root.find("node")
    if top is None or top.get("package") != PACKAGE:
        raise ValueError(f"{path.name}: hierarchy is not owned by FitTrack")
    return root


def box_valid(b):
    return len(b) == 4 and all(isinstance(n, int) for n in b) and 0 <= b[0] < b[2] <= WIDTH and 80 <= b[1] < b[3] <= 2296


def keep_mask(entries, xml):
    """Optional explicit tiny dynamic-text exclusions, otherwise no app mask.

    Each mask must correspond to a single numeric/date/time text node and must
    not cross the node's bounds. Rectangles use common fixed coordinates;
    separate arbitrary reference and candidate masks are not allowed.
    Full unmasked diagnostics are reported alongside masked acceptance metrics.
    """
    keep = np.ones((HEIGHT, WIDTH), dtype=bool)
    for x1, y1, x2, y2 in SYSTEM_BARS:
        keep[y1:y2, x1:x2] = False
    used = []
    for entry in entries:
        b = entry.get("rect", [])
        value, reference_value = entry.get("actual_text", ""), entry.get("reference_text", "")
        if not box_valid(b) or not DYNAMIC_VALUE.fullmatch(value) or not DYNAMIC_VALUE.fullmatch(reference_value):
            raise ValueError(f"invalid dynamic mask {entry!r}; only a bounded numeric/date/time text value can be excluded")
        x1, y1, x2, y2 = b
        if (x2-x1)*(y2-y1) > WIDTH*HEIGHT*0.004 or y2-y1 > 100:
            raise ValueError("dynamic mask too large; mask individual text values only")
        valid = False
        for node in xml.iter("node"):
            if node.get("package") != PACKAGE or node.get("text", "").strip() != value:
                continue
            bounds = list(map(int, re.findall(r"\d+", node.get("bounds", ""))))
            if len(bounds) == 4 and bounds[0] <= x1 < x2 <= bounds[2] and bounds[1] <= y1 < y2 <= bounds[3]:
                valid = True
                break
        if not valid:
            raise ValueError(f"dynamic mask for {value!r} has no corresponding actual UI text node and bounds")
        keep[y1:y2, x1:x2] = False
        used.append(entry)
    app_pixels = WIDTH*(2296-80)
    dynamic_pixels = app_pixels-int(keep.sum())
    if dynamic_pixels/app_pixels > 0.02:
        raise ValueError("masks exclude over 2% of app pixels; refuse to conceal broader design differences")
    return keep, used


def edge_map(rgb):
    x = rgb.astype(np.float32)
    gray = x[..., 0]*.2126 + x[..., 1]*.7152 + x[..., 2]*.0722
    gx = np.zeros(gray.shape, dtype=np.float32)
    gy = np.zeros(gray.shape, dtype=np.float32)
    gx[:, 1:-1] = abs(gray[:, 2:] - gray[:, :-2])
    gy[1:-1, :] = abs(gray[2:, :] - gray[:-2, :])
    return np.hypot(gx, gy) >= 28


def dilate(binary):
    return np.asarray(Image.fromarray(binary.astype(np.uint8)*255).filter(ImageFilter.MaxFilter(5))) > 0


def compare(ref, act, keep):
    ref_rgb = np.asarray(ref)
    act_rgb = np.asarray(act)
    delta = np.abs(ref_rgb.astype(np.int16)-act_rgb.astype(np.int16))
    max_delta = delta.max(axis=2)
    changed = max_delta > 16
    ref_edge, act_edge = edge_map(ref_rgb), edge_map(act_rgb)
    # Local 2px tolerance only for the separate geometry/letter-contour score;
    # primary pixel metric uses exact same-coordinate comparison.
    unmatched = (ref_edge & ~dilate(act_edge)) | (act_edge & ~dilate(ref_edge))
    edge_union = (ref_edge | act_edge) & keep
    tile_metrics = []
    for y in range(80, 2296, 180):
        for x in range(0, WIDTH, 180):
            rect = (x, y, min(x+180, WIDTH), min(y+180, 2296))
            x1,y1,x2,y2 = rect
            area = keep[y1:y2, x1:x2]
            if not area.any():
                continue
            pct = 100*np.count_nonzero(changed[y1:y2,x1:x2] & area)/area.sum()
            tile_metrics.append({"rect": rect, "changed_pct": round(float(pct), 3)})
    tile_metrics.sort(key=lambda t: t["changed_pct"], reverse=True)
    metrics = {
        "mean_absolute_rgb": round(float(delta[keep].mean()), 4),
        "changed_pixels_pct": round(float(100*np.count_nonzero(changed & keep)/keep.sum()), 4),
        "unmatched_edge_pct": round(float(100*np.count_nonzero(unmatched & keep)/max(1,np.count_nonzero(edge_union))), 4),
        "worst_tile_changed_pct": tile_metrics[0]["changed_pct"],
        "worst_tiles": tile_metrics[:10],
        "app_pixels_compared": int(keep.sum()),
    }
    # Diagnostic images expose deltas, not fabricated aligned renderings.
    heat = np.zeros((HEIGHT, WIDTH, 3), dtype=np.uint8)
    heat[...,0] = np.clip(max_delta*3, 0, 255).astype(np.uint8)
    heat[...,1] = np.clip((max_delta-32)*2, 0, 255).astype(np.uint8)
    heat[~keep] = (30, 66, 115)
    edges = np.zeros_like(heat)
    edges[ref_edge & keep] = (255, 85, 100)
    edges[act_edge & keep] = (80, 220, 255)
    edges[ref_edge & act_edge & keep] = (220, 220, 220)
    edges[~keep] = (30, 66, 115)
    return metrics, Image.fromarray(heat), Image.fromarray(edges)


def sheet(ref, act, heat, edges, output):
    # Full-size source PNGs are separately saved; this sheet is for scanning.
    w,h = WIDTH//2, HEIGHT//2
    result = Image.new("RGB", (4*w, h+30), "#11151e")
    draw = ImageDraw.Draw(result)
    for i,(label,img) in enumerate(zip(("Approved reference","Actual signed APK","Pixel delta (blue = masked)","Edge overlay: ref red / APK cyan"),(ref,act,heat,edges))):
        draw.text((i*w+9,7), label, fill="white")
        result.paste(img.resize((w,h),Image.Resampling.LANCZOS),(i*w,30))
    result.save(output,quality=94)


def single_candidate(actual, filename):
    matches = sorted(actual.rglob(filename))
    if len(matches) != 1:
        raise ValueError(f"{filename}: expected exactly one actual screenshot, found {len(matches)}")
    return matches[0]


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--reference-dir", type=Path, required=True)
    p.add_argument("--reference-format", choices=("png","webp"), required=True)
    p.add_argument("--actual-dir", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--manifest", type=Path, default=Path(__file__).with_name("approved_screen_manifest.json"))
    args=p.parse_args()
    manifest=json.loads(args.manifest.read_text())
    if len(manifest["screens"])!=24 or len({s["reference"] for s in manifest["screens"]})!=24:
        raise ValueError("manifest must cover all 24 unique approved screens")
    args.output.mkdir(parents=True,exist_ok=True)
    results=[]
    for s in manifest["screens"]:
        result={"screen":s["reference"],"actual":s["actual"],"result":"FAIL"}
        results.append(result)
        try:
            rp=args.reference_dir/(s["reference"]+"."+args.reference_format)
            ap=single_candidate(args.actual_dir,s["actual"])
            if sha256(rp)!=s["sha256"][args.reference_format]:
                raise ValueError(f"{rp.name}: reference checksum differs from approved file")
            xmlpath=ap.with_suffix(".xml")
            xml=hierarchy(xmlpath)
            result.update(reference_sha256=sha256(rp),actual_sha256=sha256(ap),hierarchy_sha256=sha256(xmlpath))
            ref=load_rgb(rp); act=load_rgb(ap)
            keep,used=keep_mask(s.get("dynamic_masks",[]),xml)
            metrics,heat,edges=compare(ref,act,keep)
            result.update(metrics=metrics,dynamic_masks=used)
            if used:
                unmasked,_,_=compare(ref,act,keep_mask([],xml)[0])
                result["metrics_system_bars_only"]=unmasked
            result["failures"]=[f"{key}={metrics[key]} > {limit}" for key,limit in THRESHOLDS.items() if metrics[key]>limit]
            result["result"]="PASS" if not result["failures"] else "FAIL"
            slug=s["reference"][:2]
            heat.save(args.output/(slug+"-pixel-delta.png"))
            edges.save(args.output/(slug+"-edge-overlay.png"))
            sheet(ref,act,heat,edges,args.output/(slug+"-comparison.jpg"))
        except Exception as e:
            result["error"]=str(e)
        print(result["result"],result["screen"],result.get("metrics",result.get("error")),flush=True)
    passed=sum(x["result"]=="PASS" for x in results)
    report={"viewport":[WIDTH,HEIGHT],"reference_format":args.reference_format,
            "thresholds":THRESHOLDS,"system_masks":SYSTEM_BARS,
            "passed":passed,"required":24,"screens":results}
    (args.output/"visual-report.json").write_text(json.dumps(report,indent=2)+"\n")
    lines=["# Approved 24-screen visual comparison","",f"Passed **{passed}/24**. Pixel/edge metrics exclude only documented system bars and any explicitly evidenced dynamic values. Reference mismatches are failures.","",
           "| Screen | Result | RGB MAE | >16 changed % | Edge mismatch % | Worst tile changed % |","|---|---|---:|---:|---:|---:|"]
    for r in results:
        m=r.get("metrics",{})
        lines.append("| "+r["screen"]+" | "+r["result"]+" | "+" | ".join(str(m.get(k,"—")) for k in THRESHOLDS)+" |")
    for r in results:
        if r.get("error"):
            lines.append(f"\n- {r['screen']}: {r['error']}")
    (args.output/"visual-report.md").write_text("\n".join(lines)+"\n")
    print(f"Visual acceptance: {passed}/24 pages passed.")
    return 0 if passed==24 else 1


if __name__=="__main__":
    sys.exit(main())
