#!/usr/bin/env python3
"""Exercise the signed release through visible controls on a disposable emulator."""


import argparse
import datetime
import hashlib
import pathlib
import tempfile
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
        time.sleep(.25 if attempt==0 else 2)
        # Known foreground makes repeated overlay-dismissal shell calls redundant.
        if not focused():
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

def scroll_until(root,text,up=False,attempts=6):
    """Find an assertion in successive visible hierarchies without tapping it."""
    for _ in range(attempts+1):
        if any(text.casefold() in ((n.get("text") or "")+" "+(n.get("content-desc") or "")).casefold()
               for n in root.iter("node")):
            return root
        shell("input swipe 510 530 510 1770 390" if up else "input swipe 510 1770 510 530 390")
        root=wait_ui()
    require(root,text)
    return root

def open_history(root):
    return choose(choose(choose(root,"Measure"),"Measure now"),"Measurement history")

def assert_history_controls(root,demo):
    for label in ("Export history to file","Import history from file"):
        n=require(root,label)
        assert n.get("enabled")==("false" if demo else "true"), label+" has incorrect enabled state"
        if demo:
            # A disabled control must not route to the Android file picker.
            tap_node(n)
            time.sleep(.3)
            assert focused(), label+" opened an external activity in demo"
    return wait_ui() if demo else root

def wait_document_ui():
    """Only called when a real history operation should open Android's file picker."""
    packages={"com.android.documentsui","com.google.android.documentsui"}
    for _ in range(12):
        time.sleep(.5)
        path="/sdcard/fittrack-picker.xml"
        shell("rm -f "+path)
        try:
            shell("uiautomator dump "+path)
            root=ET.fromstring(adb("exec-out","cat",path,stdout=subprocess.PIPE).stdout)
        except (ET.ParseError,subprocess.CalledProcessError):
            continue
        node=root.find("node")
        if node is not None and node.get("package") in packages:
            return root
    raise AssertionError("Android document picker did not open: "+shell("dumpsys window | grep mCurrentFocus || true"))

def doc_node(root,label):
    return next((n for n in root.iter("node")
                 if label.casefold() in [(n.get("text") or "").casefold(),
                                         (n.get("content-desc") or "").casefold()]),None)

def picker_downloads(root):
    menu=doc_node(root,"Show roots")
    assert menu is not None,"Missing picker navigation"
    tap_node(menu)
    root=wait_document_ui()
    downloads=doc_node(root,"Downloads")
    assert downloads is not None,"Downloads not available in picker"
    tap_node(downloads)
    return wait_document_ui()

def import_history_fixture(root):
    """Seed actual scale history with synthetic, intentionally duplicated rows on build 44."""
    name="fittrack-history-test-input.txt"
    today=datetime.date.today()
    lines=[
        f"{today-datetime.timedelta(days=1)} 06:30:00 | 83.25 kg",
        f"{today-datetime.timedelta(days=2)} 06:30:00 | 83.75 kg"
    ]
    expected="\n".join(lines)
    with tempfile.TemporaryDirectory() as d:
        fixture=pathlib.Path(d)/name
        fixture.write_text(expected+"\n"+lines[0]+"\n",encoding="utf-8")
        shell("mkdir -p /sdcard/Download")
        adb("push",str(fixture),"/sdcard/Download/"+name)
    root=open_history(root)
    require(root,"No saved measurements yet")
    root=assert_history_controls(root,demo=False)
    tap_node(require(root,"Import history from file"))
    picker=wait_document_ui()
    file_node=doc_node(picker,name)
    if file_node is None:
        picker=picker_downloads(picker)
        file_node=doc_node(picker,name)
    assert file_node is not None,"Synthetic history fixture not shown by Android picker"
    tap_node(file_node)
    root=wait_ui()
    require(root,"83.25 kg")
    shot("baseline-44-history-before-upgrade",root)
    return root,expected

def export_history_fixture(root,expected):
    """Verify the upgraded, undisturbed actual history through Android's document picker."""
    output="fittrack-hb411-history.txt"
    # This is only a known test output path on the disposable emulator.
    shell("rm -f /sdcard/Download/"+output)
    root=assert_history_controls(root,demo=False)
    tap_node(require(root,"Export history to file"))
    picker=picker_downloads(wait_document_ui())
    require(picker,output)
    save=doc_node(picker,"Save")
    assert save is not None,"Missing picker Save control"
    tap_node(save)
    root=wait_ui()
    actual=shell("cat /sdcard/Download/"+output)
    assert actual==expected,"Export does not contain the exact deduplicated personal fixture"
    shot("history-real-exported",root)
    return root

def save_water(root,amount):
    root=choose(choose(root,"Quick add"),"Water")
    tap(root,"Water (L)");time.sleep(.5)
    shell("input text "+amount);time.sleep(.5)
    if "mInputShown=true" in shell("dumpsys input_method"):shell("input keyevent BACK")
    root=wait_ui();require(root,amount)
    root=choose(root,"Save entry")
    root=scroll_until(root,"Manual entries")
    require(root,"Manual entries")
    return scroll_until(root,amount+"0 L" if amount=="0.5" else amount+" L")

def wait_body_model(root):
    """Require the interactive GLSurfaceView, not merely the surrounding controls."""
    for _ in range(15):
        labels=" ".join(n.get("text","") for n in root.iter("node")).lower()
        assert not any(t in labels for t in (
            "does not support interactive 3d graphics", "interactive 3d is unavailable",
            "3d model could not be prepared", "unable to initialize the offline 3d renderer",
            "you can still select regions"
        )), "3D fallback displayed instead of interactive body model"
        if "preparing offline body model" not in labels:
            n=require(root,"Interactive body model. Rotate by dragging")
            bounds=list(map(int,re.findall(r"\d+",n.get("bounds",""))))
            assert len(bounds)==4 and bounds[2]-bounds[0]>120 and bounds[3]-bounds[1]>120, "Invalid body model bounds"
            return root,bounds
        root=wait_ui()
    raise AssertionError("Offline body model did not finish loading")

def installed_version():
    info=shell("dumpsys package "+PACKAGE)
    match=re.search(r"\bversionCode=(\d+)",info)
    assert match is not None,"FitTrack package version missing"
    return int(match.group(1))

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
    root=scroll_until(root,"Weight · 7 days")
    capture("measure-weight-7-days","Weight · 7 days")
    root=scroll_until(root,"Sample HB-411 · 7 of 7 recorded days")
    capture("measure-weight-7-days-coverage","Sample HB-411 · 7 of 7 recorded days")
    root=scroll_until(root,"Measure now",up=True)
    go("Measure now")
    capture("live","Ready to measure")
    require(root,"90.00 kg")
    go("Preview measurement");capture("live-preview","90.00 kg")
    go("Scale profile");capture("scale-profile","Save profile");back()
    go("Measurement history")
    capture("history","Export history")
    require(root,"Sample weight measurements")
    require(root,"Exit demo to import or export history")
    root=assert_history_controls(root,demo=True)
    require(root,"90.00 kg")
    back()
    back()
    go("3D body visualization")
    root,bounds=wait_body_model(root)
    time.sleep(1);root,bounds=wait_body_model(wait_ui())
    capture("body","Select region")
    # Drag inside the measured model bounds rather than on the rail controls.
    x1,y1,x2,y2=bounds
    y=(y1+y2)//2
    shell("input swipe %d %d %d %d 550"%(x1+(x2-x1)//4,y,x1+3*(x2-x1)//4,y))
    time.sleep(.8);root,_=wait_body_model(wait_ui())
    capture("body-dragged","Select region")
    go("Reset")
    go("Metrics");capture("body-metrics","Waist")
    if theme=="dark":
        # Save a different synthetic circumference while the existing model screen is open.
        # Returning must refresh both the metric rail and the previous-input action.
        go("Measurements")
        tap(root,"Waist in centimeters");time.sleep(.3)
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 96")
        if "mInputShown=true" in shell("dumpsys input_method"): shell("input keyevent BACK")
        root=wait_ui();require(root,"96")
        go("Save measurements");require(root,"Saved locally")
        back();root,_=wait_body_model(root)
        capture("body-current-after-tape","96.0 cm")
        go("Previous inputs");root,_=wait_body_model(root)
        capture("body-previous","94.0 cm")
        require(root,"Previous measurements")
        go("Reference form");root,_=wait_body_model(root)
        require(root,"Generic reference form")
        go("Your inputs");root,_=wait_body_model(root)
        require(root,"96.0 cm")
    go("Body")
    go("Zoom in");capture("zoom","Zoom out");go("Reset")
    go("Side");capture("side","Zoom in")
    go("Back");capture("rear","Zoom in")
    go("Front")
    if any(n.get("content-desc")=="Previous inputs" or n.get("text")=="Previous inputs" for n in root.iter("node")):
        go("Previous inputs");root,_=wait_body_model(root)
    go("Reference form");time.sleep(1);root,_=wait_body_model(wait_ui());capture("reference","Your inputs")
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
        # The save-and-isolation assertion is in the independent upgrade-history shard.
        back()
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
    go("Goals & plan");capture("goals","Weight target")
    root=scroll_until(root,"Distance reduced · 25%");capture("goals-weight-progress","Distance reduced · 25%")
    root=scroll_until(root,"Set target",up=True)
    go("Set target");capture("target","Save");back();back()
    go("Profile");go("My profile");capture("display-name","Display name");back();go("Settings");capture("settings","Appearance")
    shell("input swipe 500 1690 500 800 350");root=wait_ui();capture("privacy","Restore scale")
    go("Advanced scale diagnostics");capture("advanced","Scan 12 seconds");back()
    shell("input swipe 500 700 500 1750 350");root=wait_ui()
    go("Reminders");capture("reminders","Weigh-in")
    root=scroll_until(root,"Water");capture("reminders-water","Water")
    root=scroll_until(root,"Workout");capture("reminders-workout","Workout");back()
    go("Sync permissions");capture("sync","Health Connect")
    go("Nutrition");capture("nutrition","Energy")
    require(root,"Protein")
    root=scroll_until(root,"Protein target progress: 78 percent")
    capture("nutrition-protein-goal","Protein target progress: 78 percent")
    require(root,"Target 130.0 g")
    go("Home")
    tile=next(n for n in root.iter("node") if n.get("content-desc","").startswith("Sleep,"))
    tap_node(tile);root=wait_ui();capture("sleep","Last 7 nights")
    go("Home");shell("input swipe 500 1600 500 700 300");root=wait_ui();go("Daily timeline");capture("timeline","Timeline")
    return root

def candidate_input():
    apk=pathlib.Path("apk-for-ui/release/app-release.apk")
    report=pathlib.Path("apk-for-ui/release/verification.txt")
    assert apk.is_file() and report.is_file(),"Signed release or verification report missing"
    verified=report.read_text(encoding="utf-8")
    digest=hashlib.sha256(apk.read_bytes()).hexdigest()
    assert f"SHA256: {digest}" in verified,"Candidate differs from package verified by build job"
    assert f"Package: {PACKAGE}" in verified and "Signer certificate SHA-256:" in verified
    version=re.search(r"Version code: (\d+) \(upgrade baseline: 44\)",verified)
    assert version and int(version.group(1))>44,"Candidate version not verified as newer than baseline"
    print("Signed candidate APK SHA256",digest,"version",version.group(1),flush=True)
    return apk,int(version.group(1))

def configure_emulator():
    assert shell("getprop ro.kernel.qemu").strip()=="1"
    shell("cmd uimode night yes")
    # Screenshot dimensions roughly match a modern 393dp phone.
    shell("wm size 1080x2340");shell("wm density 440")
    shell("settings put system font_scale 1.0")
    shell("settings put global window_animation_scale 0")
    shell("settings put global transition_animation_scale 0")
    shell("settings put global animator_duration_scale 0")
    shell("cmd statusbar collapse");shell("wm dismiss-keyguard")

def install_candidate(apk,version):
    adb("install","-r",str(apk))
    assert installed_version()==version,"Installed candidate differs from verified version"

def assert_candidate_empty(root):
    shot("home-empty-dark",root);require(root,"No score")
    root=choose(root,"Measure");shot("measure-empty-dark",root);require(root,"No saved measurements")
    assert not any("↓" in n.get("text","") or "↑" in n.get("text","") for n in root.iter("node"))
    root=choose(choose(root,"Quick add"),"Meal")
    time.sleep(2);root=wait_ui()
    shot("nutrition-real",root);require(root,"No meals for this day")
    root=choose(root,"Nutrition sources");shot("sources-real",root);require(root,"Allow nutrition access")
    shell("input keyevent BACK")
    return wait_ui()

def enter_demo(root):
    root=choose(choose(root,"Profile"),"Settings")
    return choose(root,"Start demo")

def assert_demo_home_profile(root,theme):
    shot("home-"+theme,root);require(root,"Daily habit consistency");require(root,"10,420");require(root,"7h 20m");require(root,"Today's habits")
    root=choose(root,"Profile");shot("profile-"+theme,root);require(root,"Alex Morgan");require(root,"My progress");require(root,"90.0 kg");require(root,"-3.4 kg")
    root=choose(root,"Home");require(root,"Daily habit consistency")
    return root

def theme_suite(apk,version,theme):
    install_candidate(apk,version)
    root=start()
    if theme=="dark":
        root=assert_candidate_empty(root)
        root=choose(choose(root,"Profile"),"Settings")
        root=choose(root,"Dark");root=choose(root,"Start demo")
    else:
        root=enter_demo(root)
        root=choose(choose(root,"Profile"),"Settings")
        root=choose(root,"Light")
        shot("settings-light-before-reinstall",root)
        # Test same APK reinstallation and explicit light-theme persistence in this shard.
        shell("am force-stop "+PACKAGE)
        install_candidate(apk,version)
        root=start();require(root,"Daily habit consistency")
        root=choose(choose(root,"Profile"),"Settings")
        require(root,"End demo")
        assert any("Light" in (n.get("text"),n.get("content-desc")) and n.get("selected")=="true"
                   for n in root.iter("node")),"Light appearance did not persist after reinstall"
        shot("settings-light-after-reinstall",root)
        root=choose(root,"Home")
    root=assert_demo_home_profile(root,theme)
    root=tour(root,theme)
    root=choose(root,"Exit demo");require(root,"No score")
    root=choose(root,"Measure");require(root,"No saved measurements")
    if theme=="dark":
        shell("am force-stop "+PACKAGE);shell("wm size 900x1900");shell("settings put system font_scale 1.2")
        root=start();root=choose(root,"Quick add");shot("quick-small",root);require(root,"Meal")

def upgrade_history_suite(apk,version):
    baseline=pathlib.Path("baseline-for-ui/release/app-release.apk")
    assert baseline.is_file(),"Signed upgrade baseline missing"
    baseline_sha=hashlib.sha256(baseline.read_bytes()).hexdigest()
    assert baseline_sha=="2a4b735e780a3fd15d7a4bd5856a0366db3b2e678f5aa9033e6b7023ad275a48","Wrong upgrade baseline"
    print("Signed build 44 baseline SHA256",baseline_sha,flush=True)
    adb("install","-r",str(baseline))
    assert installed_version()==44,"Build 44 was not installed"
    root=start();require(root,"No score");shot("baseline-44-home-empty-dark",root)
    root=save_water(root,"0.75");require(root,"0.75 L");shot("baseline-44-water-before-upgrade",root)
    root,expected=import_history_fixture(root)
    # No uninstall or data clear: both independent record stores must survive the upgrade.
    shell("am force-stop "+PACKAGE)
    install_candidate(apk,version)
    root=start();root=choose(root,"Quick add");root=scroll_until(root,"0.75 L")
    require(root,"0.75 L")
    assert sum(n.get("text")=="0.75 L" for n in root.iter("node"))==1,"Upgrade duplicated the baseline water record"
    shot("personal-before",root)
    root=open_history(root);require(root,"83.25 kg");shot("history-real-before-demo",root)
    print("Signed upgrade preserved original water and scale history",flush=True)

    root=enter_demo(root)
    root=save_water(root,"0.5");require(root,"0.50 L");shot("water-saved-dark",root)
    assert not any(n.get("text")=="0.75 L" for n in root.iter("node")),"Actual water mixed into demo"
    root=open_history(root);require(root,"Sample weight measurements")
    root=assert_history_controls(root,demo=True);require(root,"90.00 kg")
    assert not any(n.get("text") in ("83.25 kg","83.75 kg") for n in root.iter("node"))
    shot("history-demo-isolated-dark",root)
    root=choose(root,"Exit demo");root=choose(root,"Quick add")
    root=scroll_until(root,"0.75 L");require(root,"0.75 L");shot("personal-after",root)
    assert not any("0.50 L" in n.get("text","") for n in root.iter("node"))
    root=open_history(root);require(root,"83.25 kg")
    root=assert_history_controls(root,demo=False);shot("history-real-after-demo",root)
    export_history_fixture(root,expected)
    print("Signed upgrade and demo isolation passed: exact history export and original water preserved.",flush=True)

if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite",required=True,choices=("dark","light","upgrade-history"))
    suite=parser.parse_args().suite
    apk,version=candidate_input()
    configure_emulator()
    if suite=="upgrade-history":
        upgrade_history_suite(apk,version)
    else:
        theme_suite(apk,version,suite)
    print("Signed smoke shard passed:",suite,flush=True)
