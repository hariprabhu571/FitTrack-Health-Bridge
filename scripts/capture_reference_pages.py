#!/usr/bin/env python3
"""Capture retained approved dark visual states on a flat normalized AVD.

This is additional real signed-APK evidence, not a substitute for any of
capture_ui.py's functional, security, light-theme, or upgrade assertions.
Each page starts independently at Home. Continue other pages after a page
fails, preserve its actual screenshot, and fail the group at the end.
"""
import re
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import time

import capture_ui as ui

GROUPS = {
    "home": ("01","04","07"),
    "measure": ("02","03","24"),
    "habits": ("05","06","15"),
    "activity": ("08","09","14"),
    "nutrition": ("10","11","12"),
    "body-profile": ("13","19","23"),
    "progress": ("16","17"), # Insights removed at the user’s request; the old 24-screen comparator remains unchanged.
    "settings": ("20","21","22"),
}


def verify_device():
    print("Visual evidence device: flat/non-cutout generic Android AVD, not actual Samsung hardware", flush=True)
    print(ui.read_shell("wm size; wm density; getprop ro.product.model; getprop ro.build.version.sdk"), flush=True)
    # Preserve all system/gesture bars; record measured inset geometry without
    # changing or cropping app pixels. No immersive policy override.
    display=ui.read_shell("dumpsys window displays | grep -E 'statusBars|navigationBars|displayCutout|mDisplayInfo' || true")
    print("Actual display inset geometry:", display, flush=True)


def reset_home():
    ui.shell("am force-stop "+ui.PACKAGE)
    root=ui.start()
    ui.require(root,"Exit demo")
    root=ui.choose(root,"Home")
    ui.require(root,"Daily habit consistency")
    return root


def capture_page(page, manifest):
    root=reset_home()
    def go(label):
        nonlocal root
        root=ui.choose(root,label)
    def quick(label):
        go("Quick add");go(label)
    def profile(label):
        go("Profile");go(label)
    def home_tile(prefix):
        nonlocal root
        root=ui.scroll_until(root,prefix)
        tile=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith(prefix+","))
        ui.tap_node(tile);root=ui.wait_ui()
    expected=[]
    if page=="01":
        expected=["Daily habit consistency","Today's habits"]
    elif page=="02":
        go("Measure");expected=["Saved measurement ·","89.60 kg","Weight, 89.6 kg","BMI screening: Overweight","BFR, 27.1 %"]
    elif page=="03":
        go("Measure");go("Trends & History");expected=["Weight · 7 days","Sample scale readings · 7 of 7 recorded days","Weight chart. No point selected"]
    elif page=="04":
        go("Daily timeline");expected=["Timeline","Day Summary","Wearable (Demo)","Weight","Breakfast","Strength training","Water","Lunch","Snack","Dinner"]
    elif page=="05":
        go("Habits");expected=["Daily Completion","4/5","80% complete","Weekly Completion Trend","List of Habits","Daily Habits"]
    elif page=="06":
        go("Habits");go("Details Hit protein goal (130 g)");expected=["Habit Detail","130 g","Fixed status colors"]
    elif page=="07":
        go("Quick add");ui.assert_quick_actions(root);expected=["Close quick add","Meal","Water","Workout Stats","Workout","Sleep","Timeline","Goals & Plan"]
    elif page=="08":
        quick("Water");expected=["Today's Intake","Edit water goal","75% of goal","Log custom water amount","Water Log","3 individual entries"]
    elif page=="09":
        quick("Workout Stats");expected=["Today's Workout","Duration goal","Weekly Recorded Minutes","Add Workout","Session details"]
    elif page=="10":
        quick("Meal");expected=["Energy","Protein","Target 130.0 g"]
    elif page=="11":
        quick("Meal");go("Monthly");expected=["Monthly overview","Days with records"]
    elif page=="12":
        quick("Meal");go("Lunch");expected=["Meal detail","Lunch","410 kcal"]
    elif page=="13":
        profile("3D body view");root,_=ui.wait_body_model(root);time.sleep(.5);root,_=ui.wait_body_model(ui.wait_ui())
        # Current mode intentionally has no permanent hotspots or retired footer.
        # The approved replacement is a functional Select areas control.
        ui.assert_body_callouts(root)
        expected=["Interactive body model. Rotate by dragging horizontally.","Select areas","Measurement Set","Waist-to-Hip Ratio"]
    elif page=="14":
        profile("Body measurements");expected=["Waist","Save measurements","History (Recent)"]
    elif page=="15":
        home_tile("Sleep");expected=["Sleep Duration","7h 20m","Target 7.5–9 h","Below goal","Manual Log","Sleep Goal"]
    elif page=="16":
        quick("Goals & Plan");expected=["Weight target","Steps target","Water target","Protein target","Sleep target","Calories target","Workout target"]
    elif page=="17":
        profile("Reports");go("Weekly");expected=["Last 7 days","Weekly highlights"]
    elif page=="19":
        go("Profile");expected=["FitTrack User","Edit profile","Age, 32 years","Height, 178 cm","Sex, Male"]
    elif page=="20":
        profile("Settings");expected=["Appearance","Time, Date & Units","Time format, AM/PM","Date format, Jan 23, 2025","Saved weight display, Kilograms"]
    elif page=="21":
        profile("Devices & data sync");expected=["Sample data","Demo session · no live sync","Refresh records","Activity & Steps","Nutrition sources","Advanced Diagnostics"]
    elif page=="22":
        profile("Reminders");expected=["Water","Workout","Weigh-in"]
    elif page=="23":
        profile("Edit profile");expected=["Edit profile","Change profile photo","Display name","Age (years)","Height (cm)","Sex","Save profile"]
    elif page=="24":
        go("Measure");go("Add manual weight");expected=["Manual Weight Entry","Weight (kg)","89.2","Save entry"]
    elif page=="steps-history":
        home_tile("Steps");expected=["Open reports","Steps total · 8,420 steps","Calories, 269 kcal","Distance, No shared record","Activity sources and estimates","Steps trend","Daily step history","January 2025"]
    elif page=="calories-history":
        # The owner retired the duplicate Nutrition trends route; preserve
        # the exact dietary-calorie tile and monthly Nutrition history coverage.
        home_tile("Calories");expected=["Nutrition","Energy","920 kcal","Protein","Meals"]

    else:
        raise ValueError(page)
    # Capture the first actual target viewport before scrolling. If semantic
    # content is missing, this still leaves honest actual evidence for diffing.
    name=Path(manifest[page]["actual"]).stem
    ui.shot(name,root)
    if page=="steps-history":
        scale=float(ui.read_shell("settings get system font_scale").strip().replace("null","1.0"))
        size=ui.read_shell("wm size")
        width=int(re.findall(r"(\d+)x\d+",size)[-1])
        density=int(re.findall(r"\d+",ui.read_shell("wm density"))[-1])/160
        stacked=width/density<380 or scale>1.15
        root=ui.assert_steps_summary(root,"8,420 steps",stacked=stacked)
        if stacked:root=ui.scroll_until(root,"Open reports",up=True,attempts=8)
    for text in expected:
        if ui.visible_match(root,text) is None:
            root=ui.scroll_until(root,text,attempts=5)
        ui.require(root,text)
        assert ui.visible_match(root,text) is not None,"Expected visible UI bounds: "+text
    if page=="13":
        # Retain the initial unmodified screenshot above, then independently
        # exercise the replacement for the removed static Waist hotspot.
        root=ui.scroll_until(root,"Body View",up=True)
        root=ui.select_body_area(root,"Waist")
        ui.require(root,"Waist selected measurement · 86.0 cm · -2.3%")
        ui.assert_body_callouts(root,"Waist")
        root=ui.scroll_to_control(root,"History")
        ui.require(root,"Edit tape value")
        ui.require(root,"History")
        root=ui.scroll_until(root,"Current measurements",up=True)
        ui.require(root,"Current measurements")
        root=ui.scroll_until(root,"Saved circumference: 86.0 cm")
        ui.require(root,"Saved circumference: 86.0 cm")
    if page=="calories-history":
        root=ui.scroll_to_control(root,"Monthly",up=True);go("Monthly")
        for text in ("Monthly overview","Days with records"):
            root=ui.scroll_until(root,text);ui.require(root,text)
    print("Captured independent actual visual page",page,name,flush=True)


def main():
    p=argparse.ArgumentParser()
    p.add_argument("--group",required=True,choices=GROUPS)
    args=p.parse_args()
    manifest={s["reference"][:2]:s for s in json.loads(Path(__file__).with_name("approved_screen_manifest.json").read_text())["screens"]}
    apk,version=ui.candidate_input()
    ui.configure_emulator()
    verify_device()
    ui.install_candidate(apk,version)
    root=ui.start()
    root=ui.choose(ui.choose(root,"Profile"),"Settings")
    root=ui.choose(root,"Dark")
    root=ui.choose(root,"Start demo")
    ui.require(root,"Exit demo")
    failures=[]
    for page in GROUPS[args.group]:
        try:
            capture_page(page,manifest)
        except (AssertionError, subprocess.CalledProcessError, StopIteration, ValueError) as error:
            failures.append({"page":page,"error":str(error)})
            print("Visual page capture failed:",page,error,flush=True)
    expected={Path(manifest[page]["actual"]).stem for page in GROUPS[args.group]}
    png={p.stem for p in ui.OUT.glob("*.png")}
    xml={p.stem for p in ui.OUT.glob("*.xml")}
    report={"group":args.group,"version":version,"apk_sha256":hashlib.sha256(apk.read_bytes()).hexdigest(),
            "expected":sorted(expected),"png":sorted(png),"xml":sorted(xml),"failures":failures}
    (ui.OUT/"reference-capture-report.json").write_text(json.dumps(report,indent=2)+"\n")
    assert png==xml==expected, f"Missing or extra visual evidence: {expected-png}, {png^xml}"
    assert not failures,failures
    print("All",len(expected),"independent reference states captured and checked",flush=True)


if __name__=="__main__":
    main()
