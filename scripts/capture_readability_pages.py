#!/usr/bin/env python3
"""Additional signed APK readability evidence, independent of the approved pixel gate.

Uses the same route/data checks as reference captures at a different logical
density/font scale. First viewport screenshot and any scroll-to-label viewport
are retained. UIAutomator bounds are accessibility geometry, NOT glyph bounds:
ellipsized TextView text may still appear in XML. Inspect actual PNGs for that.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess

import capture_ui as ui
import capture_reference_pages as ref

PROFILES = {
    "s24-wide": {"size": (1080,2340), "density": 420, "font_scale": 1.0},
    "large-text": {"size": (1080,2340), "density": 480, "font_scale": 1.2},
}
BOUNDS = re.compile(r"^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$")
READABILITY_GROUPS = {**ref.GROUPS, "home": ref.GROUPS["home"]+("steps-history","calories-history")}
ORIGINAL_SIGNER = "2ec54489ec93e5ee8cfdd9b9d86b8b2c5a6b0c9129b5708a418cfa01ecc258c3"


def bounds(node):
    match=BOUNDS.fullmatch(node.get("bounds",""))
    return tuple(map(int,match.groups())) if match else None


def visible_bounds(rect,size):
    if rect is None:
        return False
    x1,y1,x2,y2=rect
    return 0<=x1<x2<=size[0] and 0<=y1<y2<=size[1]


def overlap_fraction(a,b):
    x=max(0,min(a[2],b[2])-max(a[0],b[0]))
    y=max(0,min(a[3],b[3])-max(a[1],b[1]))
    return x*y/max(1,min((a[2]-a[0])*(a[3]-a[1]),(b[2]-b[0])*(b[3]-b[1])))


def hierarchy_diagnostics(root,profile):
    size=profile["size"]
    density=profile["density"]/160
    warnings=[]
    # Only direct independent sibling text nodes, not overlapping nested
    # accessibility containers, charts, badges or decorative icon layers.
    for parent in root.iter("node"):
        leaves=[n for n in parent.findall("node") if not list(n)
                and n.get("text") and n.get("package")==ui.PACKAGE
                and not n.get("clickable")=="true" and visible_bounds(bounds(n),size)]
        for i,a in enumerate(leaves):
            for b in leaves[i+1:]:
                ratio=overlap_fraction(bounds(a),bounds(b))
                if ratio>.25:
                    warnings.append({"kind":"sibling-text-bounds-overlap",
                                     "labels":[a.get("text"),b.get("text")],
                                     "fraction":round(ratio,3),"bounds":[bounds(a),bounds(b)]})
    for n in root.iter("node"):
        if n.get("package")!=ui.PACKAGE or n.get("clickable")!="true" or not n.get("enabled")=="true":
            continue
        rect=bounds(n)
        if not visible_bounds(rect,size):
            continue
        # Informational only: Android may expand the actual touch target
        # with TouchDelegate, and partly scrolled nodes are clipped in XML.
        w,h=(rect[2]-rect[0])/density,(rect[3]-rect[1])/density
        if min(w,h)<48:
            warnings.append({"kind":"small-visible-action-bounds",
                             "label":n.get("content-desc") or n.get("text") or n.get("class"),
                             "width_dp":round(w,1),"height_dp":round(h,1),"bounds":rect})
    return warnings


def png_size(path):
    with path.open("rb") as f:
        header=f.read(24)
    assert len(header)==24 and header[:8]==b"\x89PNG\r\n\x1a\n" and header[12:16]==b"IHDR",path.name
    return struct.unpack(">II",header[16:24])


def configure(profile):
    ui.configure_emulator()  # pristine emulator/no inherited app data
    w,h=profile["size"];d=profile["density"];f=profile["font_scale"]
    ui.shell(f"set -e; wm size {w}x{h}; wm density {d}; settings put system font_scale {f}")
    size=ui.read_shell("wm size")
    density=ui.read_shell("wm density")
    font=ui.read_shell("settings get system font_scale").strip()
    # Some AVD profiles have the requested native density, in which case wm
    # omits an override. Prefer the effective override, otherwise physical.
    def effective(raw,kind):
        match=re.search(rf"(?m)^Override {kind}: (.+)$",raw) or re.search(rf"(?m)^Physical {kind}: (.+)$",raw)
        assert match,raw
        return match.group(1).strip()
    assert effective(size,"size")==f"{w}x{h}",size
    assert effective(density,"density")==str(d),density
    assert abs(float(font)-f)<.001,font
    config=ui.read_shell("am get-config; getprop ro.product.model; getprop ro.build.version.sdk")
    insets=ui.read_shell("dumpsys window displays | grep -E 'statusBars|navigationBars|displayCutout|mDisplayInfo' || true")
    print("Readability configuration, generic Android AVD (not physical Samsung):",size,density,font,config,insets,flush=True)
    return {"size":size,"density":density,"font_scale":font,"device_config":config,"insets":insets}


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--profile",required=True,choices=PROFILES)
    p.add_argument("--group",required=True,choices=READABILITY_GROUPS)
    args=p.parse_args()
    profile=PROFILES[args.profile]
    ui.OUT=Path("readability-screenshots");ui.OUT.mkdir(exist_ok=True)
    apk,version=ui.candidate_input()
    verification=apk.with_name("verification.txt").read_text()
    assert f"Signer certificate SHA-256: {ORIGINAL_SIGNER}" in verification, "Original signing certificate differs"
    config=configure(profile)
    ui.install_candidate(apk,version)
    root=ui.start()
    root=ui.choose(ui.choose(root,"Profile"),"Settings")
    root=ui.choose(root,"Dark");root=ui.choose(root,"Start demo")
    ui.require(root,"Exit demo")
    manifest={s["reference"][:2]:s for s in json.loads(Path(__file__).with_name("approved_screen_manifest.json").read_text())["screens"]}
    manifest.update({name:{"actual": name+".png"} for name in ("steps-history","calories-history")})
    original_shot,original_require,original_scroll=ui.shot,ui.require,ui.scroll_until
    report={"profile":args.profile,"group":args.group,"configuration":config,"version":version,
            "apk_sha256":hashlib.sha256(apk.read_bytes()).hexdigest(),"signer":ORIGINAL_SIGNER,
            "pages":[],"failures":[],"limitations":"XML bounds do not establish actual glyph readability or ellipsis; investigate warnings and real PNGs."}
    for page in READABILITY_GROUPS[args.group]:
        name=Path(manifest[page]["actual"]).stem
        result={"page":page,"target":name,"captures":[],"assertions":[]}
        report["pages"].append(result)
        state={"first":False,"last":None}
        def fingerprint(root):
            # Stable content/bounds fingerprint for identifying a new viewport.
            return tuple((n.get("text"),n.get("content-desc"),n.get("bounds")) for n in root.iter("node"))
        def shot(capture_name,root):
            original_shot(capture_name,root)
            result["captures"].append({"name":capture_name,"warnings":hierarchy_diagnostics(root,profile)})
            state["last"]=fingerprint(root)
            if capture_name==name:
                state["first"]=True
        def require(root,label):
            if not state["first"]:
                return original_require(root,label)
            # A duplicate semantic node may be clipped while another is visible.
            node=ui.visible_match(root,label,size=profile["size"])
            if node is None:
                candidate=original_require(root,label)  # missing-label diagnostics
                raise AssertionError(f"{label}: target bounds not visible: {bounds(candidate)}")
            if state["first"]:
                rect=bounds(node)
                assert visible_bounds(rect,profile["size"]), f"{label}: target bounds not visible: {rect}"
                result["assertions"].append({"label":label,"bounds":rect,"class":node.get("class")})
                fp=fingerprint(root)
                if fp!=state["last"]:
                    shot("readability-"+page+"-scroll-"+str(len(result["captures"])),root)
            return node
        def scroll(root,label,up=False,attempts=6):
            # A larger-font layout may place a subsequent semantic anchor above
            # the previous scroll position. Search both directions, never skip it.
            try:
                return original_scroll(root,label,up=up,attempts=attempts)
            except AssertionError:
                return original_scroll(ui.wait_ui(),label,up=not up,attempts=attempts*2)
        ui.shot,ui.require,ui.scroll_until=shot,require,scroll
        try:
            ref.capture_page(page,manifest)  # original exact route/data/semantic assertions
            assert state["first"] and result["assertions"], "Missing first viewport or semantic evidence"
        except (AssertionError,subprocess.CalledProcessError,StopIteration,ValueError) as error:
            report["failures"].append({"page":page,"error":str(error)})
            print("Readability page failed:",page,error,flush=True)
        finally:
            ui.shot,ui.require,ui.scroll_until=original_shot,original_require,original_scroll
    expected={c["name"] for p in report["pages"] for c in p["captures"]}
    png={p.stem for p in ui.OUT.glob("*.png")};xml={p.stem for p in ui.OUT.glob("*.xml")}
    report["png"]=sorted(png);report["xml"]=sorted(xml)
    (ui.OUT/"readability-report.json").write_text(json.dumps(report,indent=2)+"\n")
    assert png==xml==expected,"Readability screenshot/XML evidence mismatch"
    assert all(png_size(ui.OUT/(name+".png"))==profile["size"] for name in png),"Incorrect screenshot dimensions"
    assert all(Path(manifest[p]["actual"]).stem in png for p in READABILITY_GROUPS[args.group]),"Missing first target capture"
    assert not report["failures"],report["failures"]
    print("Readability evidence captured",len(report["pages"]),"target pages and",len(png),"actual PNG/XML pairs",flush=True)


if __name__=="__main__":
    main()

