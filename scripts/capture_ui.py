#!/usr/bin/env python3
"""Exercise the signed release through visible controls on a disposable emulator."""


import argparse
import datetime
import hashlib
import math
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

def read_shell(command):
    """Retry transient read-only ADB diagnostics; never replay an input or save."""
    for attempt in range(4):
        try:
            return shell(command)
        except subprocess.CalledProcessError as error:
            print("Read-only ADB probe failed:", command, error.returncode, flush=True)
            if attempt==3:
                raise
            time.sleep((.35,1,2)[attempt])

def focused_window_owner(dump):
    """Return actual package/UID for the currently focused WindowState, never its title."""
    current=re.search(r"(?m)^\s*mCurrentFocus=Window\{([^\s}]+)\s+[^}]*\}",dump)
    if not current:
        return None,None
    # Window title can be arbitrary (including Quick add); identify the exact
    # WindowState token in dumpsys, then inspect only its own ownership data.
    headers=list(re.finditer(r"(?m)^\s*Window #\d+ Window\{([^\s}]+)\s+[^}]*\}:?[^\n]*$",dump))
    for i,head in enumerate(headers):
        if head.group(1)!=current.group(1):
            continue
        block=dump[head.end():headers[i+1].start() if i+1<len(headers) else len(dump)]
        owner=re.search(r"(?m)^\s*mOwnerUid=(\d+)\b[^\r\n]*",block)
        if not owner:
            return None,None
        package=re.search(r"\b(?:package|packageName)=([^\s,}]+)",owner.group(0))
        if not package:
            package=re.search(r"(?m)^\s*mAttrs=\{[^}]*?\b(?:package|packageName)=([^\s,}]+)",block)
        return package.group(1) if package else None,int(owner.group(1))
    return None,None

def focused():
    package,uid=focused_window_owner(read_shell("dumpsys window windows"))
    if package is None and uid is None:
        package,uid=focused_window_owner(read_shell("dumpsys window"))
    if package is not None:
        return package==PACKAGE
    if uid is None:
        return False
    # Some platform builds omit the package field but expose the owner UID.
    # Resolve our installed package's actual UID, not an arbitrary dialog name.
    info=read_shell("pm list packages -U "+PACKAGE)
    expected=re.search(r"(?m)^package:"+re.escape(PACKAGE)+r"\s+uid:(\d+)\s*$",info)
    return expected is not None and uid==int(expected.group(1))

def wait_ui():
    for attempt in range(12):
        time.sleep(.25 if attempt==0 else 2)
        # Known foreground makes repeated overlay-dismissal shell calls redundant.
        if not focused():
            shell("cmd statusbar collapse")
            shell("wm dismiss-keyguard")
        path="/sdcard/fittrack-ui.xml"
        try:
            root=ET.fromstring(shell("rm -f "+path+" && uiautomator dump "+path+" >/dev/null && cat "+path))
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
    selected_page="Home" if page=="Timeline" else page
    if page in ('Home','Profile','Measure','Timeline','Habits') and not any(n.get("content-desc")==selected_page and n.get("selected")=="true"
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
            if label in [n.get("text"),n.get("content-desc")] or (n.get("content-desc") or "").startswith(label+", "):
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

def open_history(root,baseline=False):
    # Both the approved build49 baseline and the candidate retain the Settings
    # scale-history route even when the new compact Trends surface removes it.
    root=choose(choose(root,"Profile"),"Settings")
    return choose(root,"Scale history import / export")

def choose_timeline_source(root,label):
    root=choose(choose(root,"Home"),"Daily timeline")
    root=scroll_until(root,"Source filter")
    root=choose(root,"Source filter")
    root=choose(root,label)
    return root

def open_manual_entries(root,baseline=False):
    if baseline:
        return choose(choose(root,"Quick add"),"Manual entries")
    root=choose(choose(root,"Home"),"Daily timeline")
    root=scroll_until(root,"Source filter")
    return choose(choose(root,"Source filter"),"Manual entries")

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
        try:
            root=ET.fromstring(shell("rm -f "+path+" && uiautomator dump "+path+" >/dev/null && cat "+path))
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
    """Seed actual scale history with synthetic, intentionally duplicated rows on build 49."""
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
    root=open_history(root,baseline=True)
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
    shot("baseline-49-history-before-upgrade",root)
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

def save_water(root,amount,baseline=False):
    root=choose(choose(root,"Quick add"),"Water")
    if not baseline:
        root=choose(root,"Log custom water amount")
    tap(root,"Water (L)");time.sleep(.5)
    shell("input text "+amount);time.sleep(.5)
    if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
    root=wait_ui();require(root,amount)
    root=choose(root,"Save entry")
    root=open_manual_entries(root,baseline=baseline)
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

def tap_demo_weight_point(root,index):
    """Tap a real plotted sample point on the 7-day scale chart.

    Chart's documented paddings/coordinates are native pixels at the configured
    440 dpi. The seven fixture weights follow Demo's existing sample generator;
    we verify selected contentDescription rather than accepting the latest hero.
    """
    chart=require(root,"Weight chart. Selected point:")
    x1,y1,x2,y2=map(int,re.findall(r"\d+",chart.get("bounds")))
    width,height=x2-x1,y2-y1
    assert width>300 and height>120,"Invalid weight chart viewport"
    # Page-specific Dec 19–25 sample scale scenario; seven actual plotted
    # observations, not values parsed from the selected tooltip.
    values=[90.85,90.6,90.72,90.3,90.1,90.0,89.6]
    expected_labels=["90.85 kg","90.6 kg","90.72 kg","90.3 kg","90.1 kg","90.0 kg","89.6 kg"]
    padding=max((max(values)-min(values))*.12,abs(min(values))*.006,.1)
    span=max(values)-min(values)+padding*2
    unit=.2 if span<1 else .5 if span<2.5 else 1.0
    low=max(0,math.floor((min(values)-padding)/unit)*unit)
    high=max(low+unit,math.ceil((max(values)+padding)/unit)*unit)
    density=440/160
    # Chart grid starts after its 9dp tick labels plus 13dp padding;
    # plotted markers are inset a further 16dp on the left and 13dp
    # from the grid right (1dp from the viewport edge).
    # For the fixed 90.x kg labels, 9dp Roboto uses approximately
    # 3*5.1dp digit advances + 2.25dp period. Assert the actual selected
    # value/date below; the native nearest-point handler is not mocked.
    tick_label_width=(3*5.1+2.25)*density
    left=(13+16)*density+tick_label_width
    right=width-14*density
    top=height*.034
    bottom=height*(1-.132)
    x=left+index/6*(right-left)
    y=bottom-(values[index]-low)/(high-low)*(bottom-top)
    shell("input tap %d %d"%(x1+int(x),y1+int(y)))
    root=wait_ui()
    selected_date=DEMO_SCALE_DATE-datetime.timedelta(days=6-index)
    date_label=f"{selected_date.day} {selected_date.strftime('%b %Y')}"
    expected="Selected point: "+expected_labels[index]+" · "+date_label
    assert any(expected in (n.get("content-desc") or "") for n in root.iter("node")), expected
    return root


def installed_version():
    info=read_shell("dumpsys package "+PACKAGE)
    match=re.search(r"\bversionCode=(\d+)",info)
    assert match is not None,"FitTrack package version missing"
    return int(match.group(1))

DEMO_DATE=datetime.date(2025,1,23)
DEMO_SCALE_DATE=datetime.date(2025,12,25)
SECTIONS=("measure","body","quick","habits","analytics","profile","sync","home")

def tour(root,theme,section="full"):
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
    def contains_section(name):
        return section in ("full",name)
    def selected(label):
        assert any(n.get("selected")=="true" and (
            n.get("text")==label or (n.get("content-desc") or "").startswith(label))
            for n in root.iter("node")), "Selection not confirmed: "+label
    def scroll_selected(label):
        nonlocal root
        for _ in range(7):
            if any(n.get("selected")=="true" and (n.get("text")==label or
                (n.get("content-desc") or "").startswith(label)) for n in root.iter("node")):
                return
            shell("input swipe 510 1770 510 530 390");root=wait_ui()
        selected(label)
    if contains_section("measure"):
        go("Measure")
        capture("measure","Latest saved")
        root=scroll_until(root,"Latest saved")
        capture("measure-saved","Latest saved")
        root=scroll_until(root,"↓ 0.4 kg")
        require(root,"↓ 0.4 kg")
        root=scroll_until(root,"BMI")
        require(root,"27.8");require(root,"↓ 0.2")
        go("Trends & History")
        root=scroll_until(root,"Weight · 7 days")
        capture("measure-weight-7-days","Weight · 7 days")
        root=scroll_until(root,"Sample scale readings · 7 of 7 recorded days")
        capture("measure-weight-7-days-coverage","Sample scale readings · 7 of 7 recorded days")
        root=scroll_until(root,"Weight chart. Selected point:",up=True)
        require(root,"Selected point: 89.6 kg")
        root=tap_demo_weight_point(root,5);capture("measure-previous-point","Selected point: 90.0 kg")
        root=tap_demo_weight_point(root,0);capture("measure-first-point","Selected point: 90.85 kg")
        root=tap_demo_weight_point(root,6);require(root,"Selected point: 89.6 kg")
        go("Show full history")
        root=scroll_until(root,"Collapse history");capture("measure-expanded-history","Collapse history")
        go("Collapse history");root=scroll_until(root,"Show full history");require(root,"Show full history")
        go("Measure")
        go("Measure now")
        capture("live","Ready to measure")
        require(root,"89.60 kg")
        go("Preview measurement");capture("live-preview","89.60 kg")
        # Import/export remains on the existing Settings route.
        root=open_history(root)
        capture("history","Export history")
        require(root,"Sample weight measurements")
        require(root,"Exit demo to import or export history")
        root=assert_history_controls(root,demo=True)
        require(root,"89.60 kg")
    if contains_section("body"):
        go("Profile")
        go("3D body view")
        root,bounds=wait_body_model(root)
        time.sleep(1);root,bounds=wait_body_model(wait_ui())
        capture("body","Select region")
        x1,y1,x2,y2=bounds
        y=(y1+y2)//2
        shell("input swipe %d %d %d %d 550"%(x1+(x2-x1)//4,y,x1+3*(x2-x1)//4,y))
        time.sleep(.8);root,_=wait_body_model(wait_ui())
        capture("body-dragged","Select region")
        go("Reset")
        root,bounds=wait_body_model(root)
        x1,y1,x2,y2=bounds
        aspect=(x2-x1)/(y2-y1)
        y_extent=max(.995,.4/aspect)
        waist_y=.5-.25/(2*y_extent)
        shell("input tap %d %d"%((x1+x2)//2,y1+int(waist_y*(y2-y1))))
        root,_=wait_body_model(wait_ui())
        capture("body-hit","Waist · Current measurements")
        root=scroll_until(root,"Edit tape value")
        go("Edit tape value")
        tap(root,"Waist in centimeters")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 96")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui()
        capture("body-edit-preview","Preview · 96.0 cm")
        go("Cancel");require(root,"Saved circumference: 86.0 cm")
        if theme=="light":
            go("History");capture("body-tape-history","Waist · Tape history");require(root,"86.0");require(root,"88.0");back()
        go("Clear selection")
        root,_=wait_body_model(root);require(root,"Rotate by dragging")
        capture("body-metrics","Waist")
        if theme=="dark":
            # Save a different synthetic circumference while the existing model screen is open.
            go("Measurements")
            tap(root,"Waist in centimeters");time.sleep(.3)
            shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 96")
            if "mInputShown=true" in read_shell("dumpsys input_method"): shell("input keyevent BACK")
            root=wait_ui();require(root,"96")
            go("Save measurements");root=scroll_until(root,"Saved locally",up=True);require(root,"Saved locally")
            back();root,_=wait_body_model(root)
            capture("body-current-after-tape","96.0 cm")
            go("Previous inputs");root,_=wait_body_model(root)
            capture("body-previous","86.0 cm")
            require(root,"Previous measurements")
            go("Reference form");root,_=wait_body_model(root)
            require(root,"Generic reference form")
            go("Your inputs");root,_=wait_body_model(root)
            require(root,"96.0 cm")
            # Historical rows must reflect the successful tape edit (not the cancelled preview).
            go("Select region");go("Waist")
            go("History");capture("body-tape-history","Waist · Tape history")
            require(root,"96.0");require(root,"86.0");require(root,"88.0");back()
            go("Clear selection")
            root,_=wait_body_model(root)
        go("Zoom in");capture("zoom","Zoom out");go("Reset")
        go("Side");capture("side","Zoom in")
        go("Back");capture("rear","Zoom in")
        go("Front")
        previous=next((n for n in root.iter("node") if n.get("content-desc")=="Previous inputs" and n.get("enabled")=="true"),None)
        assert previous is not None,"Seeded actual sample tape history missing Previous inputs"
        go("Previous inputs");root,_=wait_body_model(root)
        require(root,"Previous measurements");require(root,"86.0 cm" if theme=="dark" else "88.0 cm")
        go("Reference form");time.sleep(1);root,_=wait_body_model(wait_ui());capture("reference","Your inputs")
        go("Select region");capture("regions","Anatomical region")
        go("Waist");capture("selected","Waist")
        back()
        go("Profile")
        go("Body measurements");capture("tape","Waist");back()
    if contains_section("quick"):
        go("Home")
        go("Quick add");capture("quick","Close quick add")
        for label in ("Measure","Meal","Water","Workout","Sleep","Habit"):
            require(root,label)
        go("Close quick add")
        for title,slug in [("Meal","meal"),("Water","water"),("Workout","workout"),("Sleep","sleep-entry")]:
            go("Quick add");go(title)
            if title=="Meal":
                capture("meal-import","Energy")
                root=scroll_until(root,"Breakfast");require(root,"Breakfast")
                go("Add meal · Enter manually");go("Nutrition sources");capture("writers","Sample records only");back()
                go("Add meal · Enter manually");go("Enter manually")
                root=scroll_until(root,"Save entry");capture(slug,"Save entry");back();back()
            elif title=="Water":
                capture("water","Log custom water amount")
                go("Log custom water amount");capture("water-entry","Water (L)");require(root,"Save entry");go("Cancel");back()
            elif title=="Workout":
                capture("workout","Today's Workout")
                go("Log Workout");capture("workout-entry","Duration (minutes)");require(root,"Save entry");go("Cancel");back()
            else:
                root=scroll_until(root,"Save entry");capture(slug,"Save entry");back()
        go("Measure");go("Add manual weight");capture("manual-weight","Manual Weight Entry")
        root=scroll_until(root,"Save entry");require(root,"Save entry")
        root=scroll_until(root,"Weight (kg)",up=True);tap(root,"Weight (kg)")
        require(root,"89.2")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 88.8")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();root=scroll_until(root,"Save entry");go("Save entry")
        require(root,"89.60 kg")
        go("Trends & History");go("Weight · 7 days · Select metric or source");go("Manual weight")
        root=scroll_until(root,"88.8 kg");capture("manual-weight-saved","88.8 kg");require(root,"Sample manual entries")
        go("Measure");require(root,"89.60 kg")
        go("Quick add");go("Measure")
        if not any("Ready to measure" in (n.get("text") or "") for n in root.iter("node")):
            require(root,"Latest saved")
            go("Measure now")
        require(root,"Ready to measure");back()
    if contains_section("habits"):
        go("Home");go("Quick add");go("Habit");capture("habits","Daily Habits");require(root,"4/5")
        root=scroll_until(root,"+ Add habit");go("+ Add habit");capture("habit-new","Create habit");go("Cancel")
        root=scroll_until(root,"Weekly",up=True)
        go("Weekly");capture("habits-week","Weekly");go("Monthly");capture("habits-month","Monthly");go("Daily")
        go("Details Move 8,000+ steps");capture("habit-detail","Habit Detail")
        month_label=DEMO_DATE.strftime("%B %Y")
        go("Change habit date range · "+month_label);go("Custom");capture("habit-range","Custom date range");go("Cancel")
        go("Change habit date range · "+month_label);go("30 days")
        chosen=DEMO_DATE-datetime.timedelta(days=1)
        day_label=f"{chosen.day} {chosen.strftime('%b %Y')}"
        go(day_label+" · Missed")
        root=scroll_until(root,"Selected day")
        capture("habit-selected-day","Selected day");require(root,day_label)
        for detail in ("Recorded","Target","Source"):
            root=scroll_until(root,detail);require(root,detail)
        require(root,"7518 steps");require(root,"8000 steps")
        root=scroll_until(root,"Fixed status colors",up=True)
        capture("habit-colors","Fixed status colors")
        go("Edit habit");capture("habit-edit","Edit habit");go("Cancel")
        back()
        go("Details Hit protein goal (130 g)");capture("habit-detail-reference","130 g")
    if contains_section("analytics"):
        go("Measure");go("Trends & History")
        root=scroll_until(root,"Weight · 7 days")
        capture("analytics","Weight · 7 days")
        root=scroll_until(root,"30 days",up=True)
        go("30 days");require(root,"Weight · 30 days")
        require(root,"90 days");require(root,"365 days")
        go("Weight · 30 days · Select metric or source")
        require(root,"Metric and source")
        go("Manual weight");capture("manual-chart","Manual weight · 30 days")
        require(root,"Sample manual entries")
        go("Scale weight");scroll_selected("Scale weight");selected("Scale weight")
        go("Body fat");require(root,"Body fat · 30 days");scroll_selected("Body fat")
        require(root,"24.8 %")
        go("Scale weight");scroll_selected("Scale weight");selected("Scale weight")
        # Home now opens dedicated metric history; both history routes and the report shortcut are tested.
        go("Home")
        tile=next(n for n in root.iter("node") if n.get("content-desc","").startswith("Steps,"))
        tap_node(tile);root=wait_ui()
        capture("steps-history","Steps trend");require(root,"Today's steps");require(root,"8,420 steps")
        root=scroll_until(root,"Daily step history");require(root,"Daily step history")
        root=scroll_until(root,"8,420 steps");require(root,"8,420 steps")
        root=scroll_until(root,"30 days",up=True);go("30 days");require(root,"Last 30 days");go("7 days")
        go("Select metric, Steps");go("Calories")
        capture("calories-history","Calories trend");require(root,"Today's calories");require(root,"920 kcal")
        root=scroll_until(root,"Daily calorie history");require(root,"Daily calorie history")
        root=scroll_until(root,"Open reports",up=True);go("Open reports");capture("reports","Weekly")
        go("Weekly");capture("weekly","Last 7 days")
        for title in ("Weight Trend","Steps Trend","Protein Trend","Calories Trend","Water Trend","Sleep Trend"):
            root=scroll_until(root,title);require(root,title)
        root=scroll_until(root,"Monthly",up=True);go("Monthly");capture("monthly-report","Last 30 days")
        for title in ("Weight Trend","Steps Trend","Protein Trend","Calories Trend","Water Trend","Sleep Trend"):
            root=scroll_until(root,title);require(root,title)
        go("Profile")
        go("Goals & plan");capture("goals","Weight target")
        for label in ("Steps target","Protein target","Weight target","Calories target","Sleep target","Water target"):
            root=scroll_until(root,label);require(root,label)
        capture("goals-targets","Water target")
        assert not any("Today's plan" in (n.get("text") or "") for n in root.iter("node")), "Duplicate daily plan must not remain"
        root=scroll_until(root,"Weight target",up=True);require(root,"80.0 kg")
        go("Weight target");capture("target","Save");require(root,"Set due date");back();back()
    if contains_section("profile"):
        go("Profile");go("Edit profile");capture("display-name","Edit profile")
        for label in ("Display name","Age (years)","Height (cm)","Sex","Female","Male","Not set","Save profile"):
            root=scroll_until(root,label);require(root,label)
        require(root,"Age, height and sex are used for future scale estimates")
        capture("scale-profile","Save profile")
        go("Save profile");capture("profile-saved","FitTrack User")
        root=scroll_until(root,"89.6 kg");require(root,"89.6 kg")
        go("Settings");capture("settings","Appearance")
        root=scroll_until(root,"Restore scale");capture("privacy","Restore scale")
        go("Advanced scale diagnostics");capture("advanced","Scan 12 seconds");back()
    if contains_section("sync"):
        go("Profile");go("Settings")
        go("Reminders");capture("reminders","Weigh-in")
        root=scroll_until(root,"Water");capture("reminders-water","Water")
        root=scroll_until(root,"Workout");capture("reminders-workout","Workout");back()
        go("Sync permissions");capture("sync","Sample data");require(root,"Demo session · no live sync")
        go("Nutrition");capture("nutrition","Energy")
        require(root,"Protein")
        root=scroll_until(root,"Protein target progress: 78 percent")
        capture("nutrition-protein-goal","Protein target progress: 78 percent")
        require(root,"Target 130.0 g")
        root=scroll_until(root,"Monthly",up=True)
        go("Monthly");capture("nutrition-monthly","days with records")
        require(root,"20 / 23 Days with records")
        today=DEMO_DATE
        # A different recorded date, not a redundant tap on the already selected day.
        historical=today-datetime.timedelta(days=1)
        if historical.month!=today.month:
            go("Previous nutrition month")
        historical_label=f"{historical.strftime('%a')}, {historical.day} {historical.strftime('%b %Y')}"
        go(historical_label+" · All four nutrients")
        root=scroll_until(root,"Selected day");capture("nutrition-monthly-day","Selected day")
        require(root,historical_label)
        root=scroll_until(root,"Daily",up=True);go("Daily")
        go("Add meal · Enter manually");go("More nutrients");capture("nutrition-daily-nutrients","More nutrients");go("Close")
        root=scroll_until(root,"Breakfast",up=True)
        go("Breakfast");capture("nutrition-meal-detail","Meal detail");go("Close")
        root=scroll_until(root,historical_label,up=True);go("›")
        require(root,f"{today.strftime('%a')}, {today.day} {today.strftime('%b %Y')}")
        root=scroll_until(root,"Lunch")
        go("Lunch");capture("nutrition-meal-detail-reference","Meal detail");require(root,"Lunch");require(root,"410 kcal");go("Close")
    if contains_section("home"):
        go("Home")
        root=scroll_until(root,"7h 20m")
        tile=next(n for n in root.iter("node") if n.get("content-desc","").startswith("Sleep,"))
        tap_node(tile);root=wait_ui();capture("sleep","Last 7 nights")
        root=scroll_until(root,"Saved Sleep Logs");capture("sleep-history","Saved Sleep Logs")
        go("Home");go("Daily timeline");capture("timeline","Timeline")
        root=scroll_until(root,"5 events");require(root,"5 events")
        root=choose_timeline_source(root,"Scale")
        root=scroll_until(root,"HB-411",up=True);capture("timeline-scale-filter","HB-411")
        root=scroll_until(root,"Source filter");require(root,"Scale")
        root=choose_timeline_source(root,"Manual")
        # The approved sample day has seeded manual entries; verify actual
        # positive Manual events and exclude the distinct sync-only wearable row.
        observed=set()
        for _ in range(6):
            observed.update(((n.get("text") or "")+" "+(n.get("content-desc") or "")).strip() for n in root.iter("node"))
            if any("Source filter" in v for v in observed):break
            shell("input swipe 510 1770 510 530 390");root=wait_ui()
        assert all(any(label in v for v in observed) for label in ("Weight","Breakfast","Workout","Water")), "Missing manual sample event"
        assert not any("Wearable (Demo)" in v for v in observed), "Sync wearable event leaked into Manual filter"
        root=scroll_until(root,"Source filter");require(root,"Manual")
        root=choose_timeline_source(root,"All sources")
        root=scroll_until(root,"Nutrition",up=True)
        go("Nutrition");capture("timeline-nutrition-filter","Breakfast")
    return root

def candidate_input():
    apk=pathlib.Path("apk-for-ui/release/app-release.apk")
    report=pathlib.Path("apk-for-ui/release/verification.txt")
    assert apk.is_file() and report.is_file(),"Signed release or verification report missing"
    verified=report.read_text(encoding="utf-8")
    digest=hashlib.sha256(apk.read_bytes()).hexdigest()
    assert f"SHA256: {digest}" in verified,"Candidate differs from package verified by build job"
    assert f"Package: {PACKAGE}" in verified and "Signer certificate SHA-256:" in verified
    version=re.search(r"Version code: (\d+) \(upgrade baseline: 49\)",verified)
    assert version and int(version.group(1))>49,"Candidate version not verified as newer than baseline"
    print("Signed candidate APK SHA256",digest,"version",version.group(1),flush=True)
    return apk,int(version.group(1))

def configure_emulator():
    assert read_shell("getprop ro.kernel.qemu").strip()=="1"
    # A cached AVD is allowed only if the app is absent, so each shard still
    # begins with a truly fresh installation and never inherits app data.
    assert not shell("pm list packages "+PACKAGE).strip(), "Expected pristine emulator before signed install"
    # Same modern 393dp screenshot geometry and motion settings, one ADB round trip.
    shell("set -e; cmd uimode night yes; wm size 1080x2340; wm density 440; "
          "settings put system font_scale 1.0; settings put global window_animation_scale 0; "
          "settings put global transition_animation_scale 0; settings put global animator_duration_scale 0; "
          "cmd statusbar collapse; wm dismiss-keyguard")

def install_candidate(apk,version):
    adb("install","-r",str(apk))
    assert installed_version()==version,"Installed candidate differs from verified version"

def assert_candidate_empty(root):
    shot("home-empty-dark",root);require(root,"No score")
    root=choose(root,"Measure");root=scroll_until(root,"No saved measurements");shot("measure-empty-dark",root);require(root,"No saved measurements")
    assert not any("↓" in n.get("text","") or "↑" in n.get("text","") for n in root.iter("node"))
    root=choose(choose(root,"Quick add"),"Meal")
    time.sleep(2);root=wait_ui()
    shot("nutrition-real",root);require(root,"No meals for this day")
    root=choose(choose(root,"Add meal · Enter manually"),"Nutrition sources");shot("sources-real",root);require(root,"Allow nutrition access")
    shell("input keyevent BACK")
    return wait_ui()

def enter_demo(root):
    root=choose(choose(root,"Profile"),"Settings")
    return choose(root,"Start demo")

def assert_demo_home_profile(root,theme):
    shot("home-"+theme,root);require(root,"Daily habit consistency")
    nav_labels=("Home","Habits","Quick add","Measure","Profile")
    nav_nodes=[n for n in root.iter("node") if n.get("content-desc") in nav_labels and n.get("clickable")=="true"]
    nav_order=tuple(n.get("content-desc") for n in sorted(nav_nodes,key=lambda n:int(re.findall(r"\\d+",n.get("bounds"))[0])))
    assert nav_order==nav_labels, f"Unexpected dock order: {nav_order}"
    require(root,"Open profile")
    root=choose(root,"Open profile");require(root,"My Profile");require(root,"FitTrack User")
    root=choose(root,"Home");require(root,"Daily habit consistency")
    # Verify all six dashboard tiles in order, including the actual demo data and trend.
    for label in ("Steps, 8,420","Protein, 102","Weight, 89.6 kg","Calories, 920","Sleep, 7h 20m","Water, 1.5"):
        root=scroll_until(root,label)
        node=require(root,label)
        assert (node.get("content-desc") or "").startswith(label), "Dashboard metric card missing: "+label
        if label.startswith("Weight,"):
            assert "-0.4%" in node.get("content-desc",""), "Expected actual sample weight percentage"
        if label.startswith("Calories,"):
            assert "46% of goal" in node.get("content-desc",""), "Expected actual sample calorie progress"
    root=scroll_until(root,"7h 20m",up=True);require(root,"7h 20m")
    root=scroll_until(root,"Today's habits");require(root,"Today's habits")
    root=scroll_until(root,"See all habits");require(root,"See all habits")
    assert not any((n.get("content-desc") or "").startswith("Completed ") for n in root.iter("node")), "Completed habits must not appear on Home"
    root=choose(root,"See all habits");require(root,"Daily Habits");require(root,"4/5")
    assert any(n.get("content-desc")=="Habits" and n.get("selected")=="true" for n in root.iter("node")), "Habits dock tab not selected"
    root=choose(root,"Home");require(root,"Daily habit consistency")
    root=choose(root,"Habits");require(root,"Daily Habits")
    root=choose(root,"Profile");shot("profile-"+theme,root);require(root,"FitTrack User")
    root=scroll_until(root,"89.6 kg");require(root,"89.6 kg")
    root=scroll_until(root,"My progress");require(root,"My progress")
    root=scroll_until(root,"-3.8 kg");require(root,"-3.8 kg")
    root=choose(root,"Home");require(root,"Daily habit consistency")
    return root

def theme_suite(apk,version,theme,section):
    install_candidate(apk,version)
    root=start()
    if theme=="dark":
        if section in ("full","measure"):
            root=assert_candidate_empty(root)
        root=choose(choose(root,"Profile"),"Settings")
        root=choose(root,"Dark");root=choose(root,"Start demo")
    else:
        root=enter_demo(root)
        root=choose(choose(root,"Profile"),"Settings")
        root=choose(root,"Light")
        if section in ("full","profile"):
            shot("settings-light-before-reinstall",root)
            shell("am force-stop "+PACKAGE)
            install_candidate(apk,version)
            root=start();require(root,"Daily habit consistency")
            root=choose(choose(root,"Profile"),"Settings")
            require(root,"Exit demo")
            assert any("Light" in (n.get("text"),n.get("content-desc")) and n.get("selected")=="true"
                       for n in root.iter("node")), "Light appearance did not persist after reinstall"
            shot("settings-light-after-reinstall",root)
        root=choose(root,"Home")
    if section in ("full","home"):
        root=assert_demo_home_profile(root,theme)
    else:
        require(root,"Daily habit consistency")
    root=tour(root,theme,section)
    if section in ("full","home"):
        if theme=="dark":
            root=choose(root,"Home")
            shell("settings put global animator_duration_scale 1; settings put global window_animation_scale 1; settings put global transition_animation_scale 1")
            root=choose(root,"Quick add");shot("quick-motion-dark",root);require(root,"Close quick add")
            root=choose(root,"Close quick add");require(root,"Daily habit consistency")
            shell("settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0")
        root=choose(root,"Exit demo");require(root,"No score")
        root=choose(root,"Measure");root=scroll_until(root,"No saved measurements")
        require(root,"No saved measurements")
        if theme=="dark":
            shell("am force-stop "+PACKAGE);shell("wm size 900x1900");shell("settings put system font_scale 1.2")
            root=start();root=choose(root,"Quick add");shot("quick-small",root);require(root,"Meal")

def upgrade_history_suite(apk,version):
    baseline=pathlib.Path("baseline-for-ui/release/app-release.apk")
    assert baseline.is_file(),"Signed upgrade baseline missing"
    baseline_sha=hashlib.sha256(baseline.read_bytes()).hexdigest()
    assert baseline_sha=="9e7b02dab998fed795fe8b6399ad3ed6af6c3618c26c96a259094f722689db4e","Wrong upgrade baseline"
    print("Signed build 49 baseline SHA256",baseline_sha,flush=True)
    adb("install","-r",str(baseline))
    assert installed_version()==49,"Build 49 was not installed"
    root=start();require(root,"No score");shot("baseline-49-home-empty-dark",root)
    root=save_water(root,"0.75",baseline=True);require(root,"0.75 L");shot("baseline-49-water-before-upgrade",root)
    root,expected=import_history_fixture(root)
    # No uninstall or data clear: both independent record stores must survive the upgrade.
    shell("am force-stop "+PACKAGE)
    install_candidate(apk,version)
    root=start();root=open_manual_entries(root);root=scroll_until(root,"0.75 L")
    require(root,"0.75 L")
    assert sum(n.get("text")=="0.75 L" for n in root.iter("node"))==1,"Upgrade duplicated the baseline water record"
    shot("personal-before",root)
    root=open_history(root);require(root,"83.25 kg");shot("history-real-before-demo",root)
    print("Signed upgrade preserved original water and scale history",flush=True)

    root=enter_demo(root)
    root=save_water(root,"0.65");require(root,"0.65 L");shot("water-saved-dark",root)
    assert sum(n.get("text")=="0.65 L" for n in root.iter("node"))==1,"New demo water entry missing or duplicated"
    assert not any(n.get("text")=="0.75 L" for n in root.iter("node")),"Actual water mixed into demo"
    root=open_history(root);require(root,"Sample weight measurements")
    root=assert_history_controls(root,demo=True);require(root,"89.60 kg")
    assert not any(n.get("text") in ("83.25 kg","83.75 kg") for n in root.iter("node"))
    shot("history-demo-isolated-dark",root)
    root=choose(root,"Exit demo");root=open_manual_entries(root)
    root=scroll_until(root,"0.75 L");require(root,"0.75 L");shot("personal-after",root)
    assert not any("0.65 L" in n.get("text","") for n in root.iter("node"))
    root=open_history(root);require(root,"83.25 kg")
    root=assert_history_controls(root,demo=False);shot("history-real-after-demo",root)
    export_history_fixture(root,expected)
    print("Signed upgrade and demo isolation passed: exact history export and original water preserved.",flush=True)

SCREENSHOT_GROUPS={
    "measure": ("measure","measure-saved","measure-weight-7-days","measure-weight-7-days-coverage",
                "measure-previous-point","measure-first-point","measure-expanded-history","live","live-preview","history"),
    "body": ("body","body-dragged","body-hit","body-edit-preview","body-tape-history",
             "body-metrics","zoom","side","rear","reference","regions","selected","tape"),
    "quick": ("quick","meal-import","writers","meal","water","water-entry","workout","workout-entry","sleep-entry","manual-weight","manual-weight-saved"),
    "habits": ("habits","habit-new","habits-week","habits-month","habit-detail","habit-range",
               "habit-selected-day","habit-colors","habit-edit","habit-detail-reference"),
    "analytics": ("analytics","manual-chart","steps-history","calories-history","reports","weekly","monthly-report",
                  "goals","goals-targets","target"),
    "profile": ("display-name","scale-profile","profile-saved","settings","privacy","advanced"),
    "sync": ("reminders","reminders-water","reminders-workout","sync","nutrition",
             "nutrition-protein-goal","nutrition-monthly","nutrition-monthly-day",
             "nutrition-daily-nutrients","nutrition-meal-detail","nutrition-meal-detail-reference"),
    "home": ("home","profile","sleep","sleep-history","timeline","timeline-scale-filter","timeline-nutrition-filter"),
}
UPGRADE_SCREENSHOTS={"baseline-49-home-empty-dark","baseline-49-water-before-upgrade",
 "baseline-49-history-before-upgrade","personal-before","history-real-before-demo",
 "water-saved-dark","history-demo-isolated-dark","personal-after","history-real-after-demo","history-real-exported"}
def expected_screenshots(suite,section):
    if suite=="upgrade-history":
        return UPGRADE_SCREENSHOTS.copy()
    sections=SECTIONS if section=="full" else (section,)
    names={f"{name}-{suite}" for sec in sections for name in SCREENSHOT_GROUPS[sec]}
    if suite=="dark":
        if "measure" in sections:
            names.update(("home-empty-dark","measure-empty-dark","nutrition-real","sources-real"))
        if "body" in sections:
            names.update(("body-current-after-tape-dark","body-previous-dark"))
        if "home" in sections:
            names.update(("quick-small","quick-motion-dark"))
    if suite=="light" and "profile" in sections:
        names.update(("settings-light-before-reinstall","settings-light-after-reinstall"))
    return names

def verify_screenshot_pairs(suite,section):
    expected=expected_screenshots(suite,section)
    png={p.stem for p in OUT.glob("*.png")}
    xml={p.stem for p in OUT.glob("*.xml")}
    assert png==xml, f"PNG/XML evidence mismatch: {png ^ xml}"
    assert expected <= png, f"Missing required evidence: {expected-png}"
    for name in expected:
        assert (OUT/(name+".png")).stat().st_size>0
        assert ET.parse(OUT/(name+".xml")).getroot().find("node").get("package")==PACKAGE
    print(f"Verified {len(expected)} required screenshot/hierarchy pairs for {suite}/{section}",flush=True)

if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite",required=True,choices=("dark","light","upgrade-history"))
    parser.add_argument("--section",default="full",choices=("full",*SECTIONS))
    args=parser.parse_args()
    suite,section=args.suite,args.section
    if suite=="upgrade-history" and section!="full":
        parser.error("upgrade-history must run complete")
    apk,version=candidate_input()
    configure_emulator()
    if suite=="upgrade-history":
        upgrade_history_suite(apk,version)
    else:
        theme_suite(apk,version,suite,section)
    verify_screenshot_pairs(suite,section)
    print("Signed smoke shard passed:",suite,section,flush=True)
