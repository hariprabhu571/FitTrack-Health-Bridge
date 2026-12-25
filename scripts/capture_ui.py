#!/usr/bin/env python3
"""Exercise the signed release through visible controls on a disposable emulator."""


import pathlib
import re
import subprocess

import time
import xml.etree.ElementTree as ET

PACKAGE = "com.fittrack.healthbridge"
OUT = pathlib.Path("ui-screenshots")
OUT.mkdir(exist_ok=True)
def adb(*args, **kw):
    return subprocess.run(["adb", *args], check=True, **kw)
def shell(command):
    return adb("shell", command, text=True, stdout=subprocess.PIPE).stdout

def focused():
    return any("mCurrentFocus=" in line and PACKAGE+"/" in line
               for line in shell("dumpsys window").splitlines())

def wait_ui():
    for attempt in range(12):
        time.sleep(.45 if attempt==0 else 2)
        shell("cmd statusbar collapse")
        shell("wm dismiss-keyguard")
        path="/sdcard/fittrack-ui.xml"
        shell("rm -f "+path)
        try:
            shell("uiautomator dump "+path)
            root=ET.fromstring(adb("exec-out","cat",path,stdout=subprocess.PIPE).stdout)
        except (ET.ParseError, subprocess.CalledProcessError):
            continue
        window=root.find("node")
        if window is None:
            continue
        if window.get("package")==PACKAGE and focused():
            return root
        # Only handle the emulator launcher's ANR. Never mask a FitTrack ANR.
        labels=[n.get("text","") for n in root.iter("node")]
        print("Foreground:", window.get("package"), labels[:15], flush=True)
        if window.get("package")=="android" and any(
                t.startswith("Pixel Launcher") and "responding" in t for t in labels):
            close=next((n for n in root.iter("node") if n.get("text")=="Close app"),None)
            if close is not None:
                tap_node(close)
        elif window.get("package")==PACKAGE:
            continue
        elif window.get("package") not in ("com.android.systemui","com.google.android.apps.nexuslauncher","com.android.launcher3"):
            break
        shell("am start -W -n "+PACKAGE+"/.MainActivity")
    print(shell("dumpsys window | grep mCurrentFocus || true"), flush=True)
    print(shell("logcat -d -t 300 AndroidRuntime:E '*:S'"), flush=True)
    raise AssertionError("FitTrack did not reach foreground")

def require(root,text):
    aliases=[text.lower()]
    if text=="Daily habit consistency": aliases.append("daily consistency")
    matches=[n for n in root.iter("node") if any(a in ((n.get("text") or "")+" "+(n.get("content-desc") or "")).lower() for a in aliases)]
    if not matches:
        print("Visible UI:", [(n.get("text"),n.get("content-desc"),n.get("package")) for n in root.iter("node") if n.get("text") or n.get("content-desc")], flush=True)
        print(shell("logcat -d -t 300 AndroidRuntime:E *:S"), flush=True)
        raise AssertionError("Expected visible UI: "+text)
    return matches[0]
def tap(root, description):
    n=next((n for n in root.iter("node") if n.get("content-desc")==description),None)
    if n is None: raise AssertionError("Missing control "+description)
    tap_node(n)
def tap_node(n):
    x1,y1,x2,y2=map(int,re.findall(r"\d+",n.get("bounds")))
    shell("input tap %d %d"%((x1+x2)//2,(y1+y2)//2))
def shot(name, root):
    page=name.split("-")[0].title()
    if page in ('Home','Profile','Measure','Analytics') and not any(n.get("content-desc")==page and n.get("selected")=="true"
               for n in root.iter("node")):
        raise AssertionError("Incorrect navigation selection for "+name)
    if not focused(): raise AssertionError("Overlay before "+name)
    with open(OUT/(name+".png"),"wb") as f:
        adb("exec-out","screencap","-p",stdout=f)
    if not focused(): raise AssertionError("Overlay during "+name)
    ET.ElementTree(root).write(OUT/(name+".xml"),encoding="utf-8")
def start():
    shell("cmd statusbar collapse")
    shell("wm dismiss-keyguard")
    shell("am start -W -n "+PACKAGE+"/.MainActivity")
    return wait_ui()

def choose(root,label):
    for attempt in range(5):
        for n in root.iter("node"):
            if label in [n.get("text"),n.get("content-desc")]:
                coords=list(map(int,re.findall(r"\d+",n.get("bounds"))))
                if len(coords)==4 and coords[3]-coords[1]>30:
                    tap_node(n)
                    return wait_ui()
        shell("input swipe 510 1770 510 530 390")
        root=wait_ui()
    require(root,label)
    raise AssertionError("Missing exact control "+label)

def tour(root,theme):
    def capture(name,expected):
        print("Checking",name,theme,flush=True)
        shot(name+"-"+theme,root)
        require(root,expected)
    def go(t):
        nonlocal root
        print("Open",t,flush=True)
        root=choose(root,t)
    def back():
        nonlocal root
        shell("input keyevent BACK")
        root=wait_ui()
    go("Measure")
    capture("measure","Latest saved")
    require(root,"↓ −0.40 kg")
    require(root,"↓ −0.1")
    go("Measure now")
    capture("live","Ready to measure")
    require(root,"90.00 kg")
    go("Preview measurement");capture("live-preview","90.00 kg")
    for label,expected,slug in [("Scale profile","Save profile","scale-profile"),("Measurement history","Export history","history")]:
        go(label);capture(slug,expected);back()
    back()
    go("3D body visualization")
    for _ in range(15):
        if not any("Preparing offline" in n.get("text","") for n in root.iter("node")): break
        root=wait_ui()
    time.sleep(1)
    capture("body","Select region")
    go("Metrics");capture("body-metrics","Waist");go("Body")
    go("Zoom in");capture("zoom","Zoom out");go("Reset")
    go("Side");capture("side","Zoom in")
    go("Back");capture("rear","Zoom in")
    go("Front");go("Reference form");time.sleep(4);root=wait_ui();capture("reference","Your inputs")
    go("Select region");capture("regions","Anatomical region")
    go("Waist");capture("selected","Waist")
    back()
    go("Quick add");capture("quick","Manual weight")
    for title,slug in [("Meal","meal"),("Water","water"),("Workout","workout"),("Sleep","sleep-entry"),("Manual weight","manual-weight")]:
        go(title)
        if title=="Meal":
            capture("meal-import","Demo meals")
            go("Nutrition sources");capture("writers","Sample records only");back()
            go("Enter manually")
        capture(slug,"Save entry")
        if theme=="dark" and title=="Water":
            tap(root,"Water (L)");time.sleep(1)
            shell("input text 0.5");time.sleep(.5)
            if "mInputShown=true" in shell("dumpsys input_method"): shell("input keyevent BACK")
            root=wait_ui();require(root,"0.5")
            go("Save entry");require(root,"Manual entries");shell("input swipe 500 1650 500 850 350");root=wait_ui();capture("water-saved","0.50 L")
        else:back()
        if title=="Meal":back()
    go("Tape measurement");capture("tape","Waist")
    back();go("Scale reading");require(root,"Ready to measure");back();go("Habit");capture("habits","Add habit")
    go("+ Add habit");capture("habit-new","Create habit");back()
    go("Weekly");capture("habits-week","Weekly");go("Monthly");capture("habits-month","Monthly");go("Daily")
    go("Details 10,000 steps");capture("habit-detail","30 days")
    go("Custom");capture("habit-range","Custom date range");back()
    go("Customize calendar colors");capture("habit-colors","Calendar status colors");back()
    go("Edit habit");capture("habit-edit","Edit habit");back()
    go("Analytics");capture("analytics","Weight trend")
    go("Manual");capture("manual-chart","Manual");go("HB-411")
    go("Weekly / monthly reports");capture("reports","Weekly");go("Weekly");capture("weekly","Last 7 days");back()
    go("Insights");capture("insights","Weight trend");back()
    go("Goals & plan");capture("goals","Weight target");go("Set target");capture("target","Save");back();back()
    go("Profile");go("My profile");capture("display-name","Display name");back();go("Settings");capture("settings","Appearance")
    shell("input swipe 500 1690 500 800 350");root=wait_ui();capture("privacy","Restore scale")
    go("Advanced scale diagnostics");capture("advanced","Scan 12 seconds");back()
    shell("input swipe 500 700 500 1750 350");root=wait_ui()
    go("Reminders");capture("reminders","Weigh-in");back()
    go("Sync permissions");capture("sync","Health Connect")
    go("Nutrition");capture("nutrition","Energy")
    go("Home")
    tile=next(n for n in root.iter("node") if n.get("content-desc","").startswith("Sleep,"))
    tap_node(tile);root=wait_ui();capture("sleep","Last 7 nights")
    go("Home");shell("input swipe 500 1600 500 700 300");root=wait_ui();go("Daily timeline");capture("timeline","Timeline")
    return root

if __name__ == "__main__":
    apk=next(pathlib.Path("apk-for-ui").rglob("app-release.apk"))
    assert shell("getprop ro.kernel.qemu").strip()=="1"
    adb("install","-r",str(apk))
    shell("cmd uimode night yes")
    import hashlib
    print("Signed APK SHA256",hashlib.sha256(apk.read_bytes()).hexdigest(),flush=True)
    # Screenshot dimensions roughly match a modern 393dp phone.
    shell("wm size 1080x2340");shell("wm density 440")
    shell("settings put system font_scale 1.0")
    shell("settings put global window_animation_scale 0")
    shell("settings put global transition_animation_scale 0")
    shell("settings put global animator_duration_scale 0")
    shell("cmd statusbar collapse");shell("wm dismiss-keyguard")

    root=start();shot("home-empty-dark",root);require(root,"No score")
    root=choose(root,"Measure");shot("measure-empty-dark",root);require(root,"No saved measurements")
    assert not any("↓" in n.get("text","") or "↑" in n.get("text","") for n in root.iter("node"))
    root=choose(choose(root,"Quick add"),"Meal")
    time.sleep(2);root=wait_ui()
    shot("nutrition-real",root);require(root,"No meals for this day")
    root=choose(root,"Nutrition sources");shot("sources-real",root);require(root,"Allow nutrition access")
    shell("input keyevent BACK");root=wait_ui()
    # Create a single local entry on this disposable device to prove isolation.
    root=choose(choose(root,"Quick add"),"Water")
    tap(root,"Water (L)");time.sleep(1);shell("input text 0.75");time.sleep(.5)
    if "mInputShown=true" in shell("dumpsys input_method"):shell("input keyevent BACK")
    root=choose(wait_ui(),"Save entry")
    shell("input swipe 500 1650 500 850 350");root=wait_ui()
    require(root,"0.75 L");shot("personal-before",root)
    root=choose(choose(root,"Profile"),"Settings")
    root=choose(root,"Dark");root=choose(root,"Start demo")
    for theme in ["dark","light"]:
        if theme=="light":
            shell("am force-stop "+PACKAGE)
            adb("install","-r",str(apk))
            root=start()
            root=choose(choose(root,"Profile"),"Settings")
            root=choose(root,"Light");root=choose(root,"Home")
        shot("home-"+theme,root);require(root,"Daily habit consistency");require(root,"10,420");require(root,"7h 20m");require(root,"Today's habits")
        root=choose(root,"Profile");shot("profile-"+theme,root);require(root,"Alex Morgan");require(root,"My progress");require(root,"90.0 kg");require(root,"-3.4 kg")
        root=choose(root,"Home");require(root,"Daily habit consistency")
        root=tour(root,theme)
    root=choose(root,"Exit demo");require(root,"No score")
    root=choose(root,"Measure");require(root,"No saved measurements")
    root=choose(root,"Quick add");shell("input swipe 500 1650 500 850 350");root=wait_ui()
    require(root,"0.75 L");shot("personal-after",root)
    assert not any("0.50 L" in n.get("text","") for n in root.iter("node"))
    shell("am force-stop "+PACKAGE);shell("wm size 900x1900");shell("settings put system font_scale 1.2")
    root=start();root=choose(root,"Quick add");shot("quick-small",root);require(root,"Meal")
    print("Signed smoke test passed: sample and personal records stayed separate.")
