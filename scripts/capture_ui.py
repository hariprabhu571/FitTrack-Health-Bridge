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

def visible_match(root,text,size=None):
    """Find a semantic match with actual positive on-screen accessibility bounds.

    Some Android dumps expose children just beyond a clipped ScrollView with
    inverted bounds (top below bottom). Text alone is not visible evidence.
    """
    aliases=[text.casefold()]
    if text=="Daily habit consistency": aliases.append("daily consistency")
    for n in root.iter("node"):
        if not any(a in ((n.get("text") or "")+" "+(n.get("content-desc") or "")).casefold() for a in aliases):
            continue
        match=re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]",n.get("bounds") or "")
        if match is None:continue
        x1,y1,x2,y2=map(int,match.groups())
        if not (0<=x1<x2 and 0<=y1<y2):continue
        if size is not None and (x2>size[0] or y2>size[1]):continue
        return n
    return None

def require(root,text):
    aliases=[text.lower()]
    if text=="Daily habit consistency": aliases.append("daily consistency")
    matches=[n for n in root.iter("node") if any(a in ((n.get("text") or "")+" "+(n.get("content-desc") or "")).lower() for a in aliases)]
    if not matches:
        print("Visible UI:", [(n.get("text"),n.get("content-desc"),n.get("package")) for n in root.iter("node") if n.get("text") or n.get("content-desc")], flush=True)
        print(shell("logcat -d -t 300 AndroidRuntime:E *:S"), flush=True)
        raise AssertionError("Expected visible UI: "+text)
    return matches[0]
def assert_quick_actions(root):
    expected=("Meal","Water","Workout","Sleep","Timeline","Goals & Plan")
    clickable=[n for n in root.iter("node") if n.get("clickable")=="true"]
    actions=[n for n in clickable if n.get("content-desc") in expected]
    order=tuple(n.get("content-desc") for n in sorted(actions,key=lambda n:int(re.findall(r"\d+",n.get("bounds"))[1])))
    assert order==expected,f"Unexpected Quick Add row order: {order}"
    assert sum(n.get("content-desc")=="Measure" for n in clickable)==1,"Measure must be available only from the dock"
    assert sum(n.get("content-desc")=="Habits" for n in clickable)==1,"Habits must be available only from the dock"
    assert not any(n.get("content-desc")=="Habit" for n in clickable),"Redundant Habit quick action remains"
    require(root,"Close quick add")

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
    # The native day-summary metric picker owns the accessibility hierarchy;
    # its underlying dock cannot be observed until a choice closes it. The
    # caller verifies the Home selection immediately before/after the picker.
    native_day_summary_picker=name in ("timeline-metric-dropdown-dark","timeline-metric-dropdown-light")
    if page in ('Home','Profile','Measure','Timeline','Habits') and not native_day_summary_picker and not any(n.get("content-desc")==selected_page and n.get("selected")=="true"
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
    observed=[]
    for attempt in range(5):
        candidates=[]
        for n in root.iter("node"):
            if label in [n.get("text"),n.get("content-desc")] or (n.get("content-desc") or "").startswith(label+", "):
                coords=list(map(int,re.findall(r"\d+",n.get("bounds",""))))
                observed.append((n.get("text"),n.get("content-desc"),n.get("bounds"),n.get("clickable"),n.get("enabled")))
                if len(coords)==4 and coords[2]-coords[0]>30 and coords[3]-coords[1]>30 and n.get("enabled")!="false":
                    candidates.append(n)
        # Prefer the actual accessible action over a title or child text with
        # the same label, retaining the visible-text fallback for native UI.
        if candidates:
            target=next((n for n in candidates if n.get("clickable")=="true"),candidates[0])
            tap_node(target)
            return wait_ui()
        shell("input swipe 510 1770 510 530 390")
        root=wait_ui()
    print("Exact control candidates:",observed,flush=True)
    require(root,label)
    raise AssertionError("Missing exact usable control "+label)

def assert_card_target(root,label):
    """Require a real, tappable card at least 48dp high and wide, including a partial row."""
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    minimum=round(48*density)-1
    observed=[]
    for _ in range(6):
        for n in root.iter("node"):
            desc=n.get("content-desc") or ""
            if desc==label or desc.startswith(label+", "):
                bounds=list(map(int,re.findall(r"\d+",n.get("bounds",""))))
                observed.append((desc,n.get("bounds"),n.get("clickable")))
                if n.get("clickable")=="true" and len(bounds)==4 and bounds[2]-bounds[0]>=minimum and bounds[3]-bounds[1]>=minimum:
                    return root
        shell("input swipe 510 1770 510 530 390")
        root=wait_ui()
    raise AssertionError("Collapsed or inaccessible card: "+label+" observed "+str(observed))

def scroll_until(root,text,up=False,attempts=6):
    """Find an actually visible assertion without tapping it."""
    for attempt in range(attempts+1):
        if visible_match(root,text) is not None:
            return root
        if attempt==attempts:break
        shell("input swipe 510 530 510 1770 390" if up else "input swipe 510 1770 510 530 390")
        root=wait_ui()
    require(root,text)  # preserve missing-label diagnostics
    raise AssertionError("Expected visible UI bounds: "+text)

def open_history(root,baseline=False):
    root=choose(choose(root,"Profile"),"Settings")
    # The signed baseline still has the old direct route. The candidate moves
    # it into Advanced Diagnostics without changing the actual history store.
    if not baseline:root=choose(root,"Advanced scale diagnostics")
    return choose(root,"Scale history import / export")

def open_manual_entries(root,baseline=False):
    if baseline:
        return choose(choose(root,"Quick add"),"Manual entries")
    # The Timeline source-filter panel was intentionally removed. Manual records
    # remain directly accessible via the dock's existing Quick Add long press.
    root=choose(root,"Home")
    controls=[n for n in root.iter("node") if n.get("content-desc")=="Quick add" and n.get("clickable")=="true"]
    node=max(controls,key=lambda n:int(re.findall(r"\d+",n.get("bounds"))[1]))
    x1,y1,x2,y2=map(int,re.findall(r"\d+",node.get("bounds")))
    x=(x1+x2)//2;y=(y1+y2)//2
    shell(f"input swipe {x} {y} {x} {y} 850")
    root=wait_ui();require(root,"Manual entries")
    return root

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
    chart=require(root,"Weight chart.")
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
        capture("measure","Saved measurement")
        root=scroll_until(root,"Saved measurement")
        capture("measure-saved","89.60 kg")
        root=scroll_until(root,"↓ 0.4 kg")
        require(root,"↓ 0.4 kg")
        assert not any((n.get("text") or "")=="Latest saved" for n in root.iter("node")), "Idle hero still has a static heading"
        root=scroll_until(root,"Add manual weight")
        labels=("Add manual weight","Trends & History","Start measurement")
        controls=[]
        for desc in labels:
            matches=[n for n in root.iter("node") if n.get("content-desc")==desc and n.get("clickable")=="true"]
            assert len(matches)==1, "Missing or duplicate Measure action: "+desc
            controls.append(tuple(map(int,re.findall(r"\d+",matches[0].get("bounds")))))
        assert len({b[1] for b in controls})==1, "Measure actions must share one horizontal row"
        assert controls[0][2]<=controls[1][0] and controls[1][2]<=controls[2][0], "Incorrect Measure action order or overlap"
        shot("measure-actions-"+theme,root)
        root=scroll_until(root,"Weight, 89.6 kg")
        metric_bounds=[]
        for value in ("Weight, 89.6 kg","BMI, 27.8","BFR, 27.1 %"):
            n=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith(value))
            metric_bounds.append(tuple(map(int,re.findall(r"\d+",n.get("bounds")))))
        assert len({b[1] for b in metric_bounds})==1 and metric_bounds[0][2]<=metric_bounds[1][0] and metric_bounds[1][2]<=metric_bounds[2][0], "Measure metrics must use three columns"
        row_control=next((n for n in root.iter("node") if n.get("content-desc")==labels[0]),None)
        if row_control is not None:
            assert metric_bounds[0][1]>=int(re.findall(r"\d+",row_control.get("bounds"))[3]), "Measure cards precede action row"
        require(root,"↓ 0.2")
        capture("measure-grid","BFR, 27.1 %")
        for expected in (
            "Body Water, 53.9 %","Bone Mass, 3.1 kg","BMR, 1720 kcal/day",
            "Protein Rate, 16.9 %","Physical Age, 28 yr","Visceral Fat Index, 11",
            "Subcutaneous Fat, 23.4 %","Fat Mass, 24.3 kg","Protein Mass, 15.1 kg",
            "Obesity Level, Overweight","Body Type, Overweight","Obesity Index, 26.4 %",
            "Muscle Rate, 41.1 %","Muscle Mass, 36.8 kg","Standard Weight, 70.9 kg",
            "Weight Control, -18.7 kg","Lean Body Mass, 65.3 kg"):
            root=scroll_until(root,expected)
            require(root,expected)
            assert not any((n.get("text") or "")=="Measurement status" for n in root.iter("node")), "Old status card remains"
        capture("measure-body-composition","Lean Body Mass, 65.3 kg")
        root=assert_card_target(root,"Lean Body Mass")
        root=scroll_until(root,"Visceral Fat Index, 11",up=True)
        go("Visceral Fat Index")
        capture("measure-visceral-trend","Visceral Fat Index · 7 days")
        go("Measure")
        go("Trends & History")
        root=scroll_until(root,"Weight · 7 days")
        capture("measure-weight-7-days","Weight · 7 days")
        root=scroll_until(root,"Sample scale readings · 7 of 7 recorded days")
        capture("measure-weight-7-days-coverage","Sample scale readings · 7 of 7 recorded days")
        root=scroll_until(root,"Weight chart.",up=True)
        require(root,"Weight chart. No point selected")
        assert "Selected point:" not in (require(root,"Weight chart.").get("content-desc") or "")
        root=tap_demo_weight_point(root,5);capture("measure-previous-point","Selected point: 90.0 kg")
        root=tap_demo_weight_point(root,0);capture("measure-first-point","Selected point: 90.85 kg")
        root=tap_demo_weight_point(root,6);require(root,"Selected point: 89.6 kg")
        root=scroll_until(root,"30 days",up=True);go("30 days")
        require(root,"Weight chart. No point selected")
        go("7 days");require(root,"Weight chart. No point selected")
        expected_cards=("Scale weight","BMI","BFR","Body Water","Bone Mass","BMR","Protein Rate","Physical Age","Visceral Fat Index","Subcutaneous Fat","Fat Mass","Protein Mass","Obesity Level","Body Type","Obesity Index","Muscle Rate","Muscle Mass","Standard Weight","Weight Control","Lean Body Mass")
        root=scroll_until(root,"Body metrics")
        seen=set()
        for _ in range(9):
            visible={label:next((n for n in root.iter("node") if (n.get("content-desc") or "").startswith(label+", ")),None) for label in expected_cards}
            seen.update(label for label,n in visible.items() if n is not None)
            if all(visible[label] is not None for label in expected_cards[:3]):
                coords=[list(map(int,re.findall(r"\d+",visible[label].get("bounds","")))) for label in expected_cards[:3]]
                assert len({r[0] for r in coords})==3 and max(r[1] for r in coords)-min(r[1] for r in coords)<=2,"Expected three cards in first row"
            assert not any("Measurement history" in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
            if len(seen)==len(expected_cards): break
            shell("input swipe 510 1700 510 650 390");root=wait_ui()
        assert set(expected_cards)==seen,"Missing body metric cards: "+str(set(expected_cards)-seen)
        capture("measure-body-metrics","Lean Body Mass")
        root=assert_card_target(root,"Lean Body Mass")
        go("Measure")
        go("Start measurement")
        # Demo preview is inline, not persisted and uses the existing app page.
        # The controller retains the stable preview long enough to capture.
        for _ in range(3):
            if any("Measured" in (n.get("content-desc") or "") and "90.00 kg" in (n.get("content-desc") or "") for n in root.iter("node")):break
            root=wait_ui()
        capture("measure-inline-demo","90.00 kg")
        require(root,"Measured")
        assert any(n.get("content-desc")=="Measure" and n.get("selected")=="true" for n in root.iter("node")), "Live preview left Measure page"
        for _ in range(7):
            root=wait_ui()
            if any("Saved measurement · 89.60 kg" in (n.get("content-desc") or "") for n in root.iter("node")):break
        capture("measure-inline-restored","Saved measurement · 89.60 kg")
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
        go("Quick add");capture("quick","Close quick add");assert_quick_actions(root)
        go("Close quick add");require(root,"Daily habit consistency")
        go("Quick add");go("Dismiss quick actions");require(root,"Daily habit consistency")
        go("Quick add");back();require(root,"Daily habit consistency")
        go("Quick add");go("Timeline");require(root,"Timeline")
        root=scroll_until(root,"Day Summary, view trends");require(root,"Day Summary, view trends")
        go("Home")
        go("Quick add");go("Goals & Plan");root=scroll_until(root,"Weight target");require(root,"Weight target")
        go("Home")
        for title,slug in [("Meal","meal"),("Water","water"),("Workout","workout"),("Sleep","sleep-entry")]:
            go("Quick add");go(title)
            if title=="Meal":
                capture("meal-import","Energy")
                root=scroll_until(root,"Breakfast");require(root,"Breakfast")
                # The separate More control keeps all three pre-existing options
                # reachable without gating the direct Add Meal form.
                go("Nutrition options");require(root,"Nutrition trends");require(root,"More nutrients")
                go("Nutrition sources");capture("writers","Sample records only");back()
                go("Add meal")
                capture(slug,"Save entry")
                for label in ("Meal name","Energy (kcal)","Protein (g)","Carbohydrates (g)","Fat (g)","Add Meal Photo","Cancel"):
                    root=scroll_until(root,label);require(root,label)
                assert not any((n.get("text") or "") in ("Enter manually","Nutrition sources") for n in root.iter("node")), "Obsolete intermediate Add Meal options"
                go("Add Meal Photo");require(root,"Save entry")  # demo blocks real photo access
                go("Save entry");require(root,"Save entry")  # empty macros must not save/dismiss
                if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                root=wait_ui();go("Cancel")
                go("Add meal");tap(root,"Meal name")
                shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text UI%smeal")
                root=wait_ui();root=scroll_until(root,"Energy (kcal)")
                tap(root,"Energy (kcal)");shell("input text 123")
                if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                root=wait_ui();go("Save entry")
                root=scroll_until(root,"UI meal");capture("meal-saved","UI meal");require(root,"123 kcal");require(root,"Sample manual entry")
                back()
            elif title=="Water":
                capture("water","Today's Intake · 1.5 L · Target 2.0 L · 75% of goal")
                require(root,"+250 mL");require(root,"+500 mL");require(root,"+750 mL")
                go("Previous water day");require(root,"Daily intake · 2.0 L");require(root,"100% of goal")
                go("Next water day");require(root,"Today's Intake · 1.5 L")
                go("Monthly");capture("water-monthly","Monthly overview")
                require(root,"55.4 L");require(root,"Goal met days · 20 of 23 recorded days");require(root,"23 of 23 elapsed days recorded")
                go("Previous water month");require(root,"December 2024")
                go("Next water month");require(root,"January 2025")
                date_label=f"{DEMO_DATE.strftime('%a')}, {DEMO_DATE.day} {DEMO_DATE.strftime('%b %Y')}"
                go(date_label+" · 1.5 L · Below goal")
                root=scroll_until(root,"Selected day: ");require(root,"1.5 L")
                go("Open selected water day");require(root,"Today's Intake · 1.5 L")
                root=scroll_until(root,"3 individual entries");capture("water-entries","3 individual entries")
                for time_label in ("2:14 PM","11:10 AM","8:15 AM"):
                    root=scroll_until(root,"Water entry · "+str(DEMO_DATE.day)+" Jan · "+time_label+" · 500 mL")
                root=scroll_until(root,"Log custom water amount",up=True)
                go("Log custom water amount");capture("water-entry","Water (L)");require(root,"Save entry");go("Cancel");back()
            elif title=="Workout":
                capture("workout","Today's Workout")
                require(root,"No target")
                goal_node=require(root,"Workout duration · 45 min")
                weekly_node=require(root,"Weekly recorded minutes.")
                gb=tuple(map(int,re.findall(r"\d+",goal_node.get("bounds"))))
                wb=tuple(map(int,re.findall(r"\d+",weekly_node.get("bounds"))))
                assert gb[2]<=wb[0] and gb[1]<wb[3] and wb[1]<gb[3], "Workout goal and weekly chart must share one row"
                go("Set workout goal")
                tap(root,"Workout goal (minutes)");shell("input text 60")
                if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                root=wait_ui();go("Save goal")
                capture("workout-goal","Workout duration · 45 min · Goal 60 min · 75 percent of goal")
                go("Previous workout day")
                capture("workout-past","Workout duration · 30 min · Goal 60 min · 50 percent of goal")
                go("Add Workout");capture("workout-entry","Duration (minutes)")
                require(root,"Workout date ·");require(root,"Save entry");go("Cancel")
                require(root,"Workout duration · 30 min")
                go("Add Workout");tap(root,"Duration (minutes)");shell("input text 12")
                if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                root=wait_ui();go("Save entry")
                require(root,"Workout duration · 12 min · Goal 60 min · 20 percent of goal")
                root=scroll_until(root,"Workout, 12 min");require(root,"Workout, 12 min")
                root=scroll_until(root,"Next workout day",up=True);go("Next workout day")
                require(root,"Workout duration · 45 min")
                go("Edit workout goal");go("Clear goal");require(root,"No target");back()
            else:
                require(root,"Sleep Duration");root=scroll_until(root,"Log sleep duration");go("Log sleep duration")
                root=scroll_until(root,"Save entry");capture(slug,"Save entry");back();back()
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
        go("Home");go("Measure")
        # Measure is reached directly through its dedicated dock destination.
        require(root,"Saved measurement · 89.60 kg")
        require(root,"Start measurement")
        assert not any(n.get("text")=="Latest saved" for n in root.iter("node")), "Obsolete idle heading"
        back()
    if contains_section("habits"):
        go("Home");go("Habits");capture("habits","Daily Completion");require(root,"4/5");require(root,"80% complete")
        root=scroll_until(root,"Weekly Completion Trend");require(root,"Weekly Completion Trend")
        # When all three are visible, their vertical placement must be ring, chart, tabs.
        ordered=[next((n for n in root.iter("node") if n.get("text")==text),None) for text in ("Daily Completion","Weekly Completion Trend","Daily")]
        if all(n is not None for n in ordered):
            tops=[int(re.findall(r"\d+",n.get("bounds"))[1]) for n in ordered]
            assert tops==sorted(set(tops)),f"Habits sections out of order: {tops}"
        root=scroll_until(root,"List of Habits");require(root,"List of Habits")
        root=scroll_until(root,"Details Move 8,000+ steps");capture("habits-list","Details Move 8,000+ steps")
        require(root,"Open habit Move 8,000+ steps")
        root=scroll_until(root,"+ Add habit")
        assert not any(n.get("text") in ("Habit history","Habit Details") for n in root.iter("node"))
        go("+ Add habit");capture("habit-new","Create habit")
        root=scroll_until(root,"Choose Water icon");go("Choose Water icon")
        assert any(n.get("content-desc")=="Choose Water icon" and n.get("selected")=="true" for n in root.iter("node"))
        root=scroll_until(root,"Selected: Water");require(root,"Selected: Water")
        go("Cancel")
        root=scroll_until(root,"Weekly",up=True)
        go("Weekly");root=scroll_until(root,"Weekly Habits");capture("habits-week","Weekly Habits")
        root=scroll_until(root,"Monthly",up=True)
        go("Monthly");root=scroll_until(root,"Monthly Habits");capture("habits-month","Monthly Habits")
        root=scroll_until(root,"Daily",up=True);go("Daily")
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
        root=scroll_until(root,"Edit habit",up=True);go("Edit habit");capture("habit-edit","Edit habit")
        require(root,"Archive habit");require(root,"Delete habit")
        go("Archive habit");require(root,"Archive habit?");go("Cancel");require(root,"Edit habit")
        go("Delete habit");require(root,"Delete Move 8,000+ steps?");go("Cancel");require(root,"Edit habit")
        go("Cancel")
        back()
        # The preview has a logical present of Jan 23, 2025; the next day cannot
        # be logged, while a selected genuine past manual sample check-in can.
        go("Details Drink 2.0 L water");go("24 Jan 2025 · Future")
        root=scroll_until(root,"Selected day");require(root,"Future sample date · Demo today is 23 Jan 2025")
        assert not any(n.get("text")=="Mark completed" for n in root.iter("node"))
        root=scroll_until(root,"January 2025",up=True);go("‹")
        go("24 Dec 2024 · Completed");root=scroll_until(root,"Mark missed");go("Mark missed")
        root=scroll_until(root,"24 Dec 2024 · Missed",up=True);go("24 Dec 2024 · Missed")
        root=scroll_until(root,"Clear check-in");go("Clear check-in")
        root=scroll_until(root,"24 Dec 2024 · No data",up=True);go("24 Dec 2024 · No data")
        root=scroll_until(root,"Mark completed");go("Mark completed")
        root=scroll_until(root,"24 Dec 2024 · Completed",up=True);go("24 Dec 2024 · Completed")
        root=scroll_until(root,"Sample manual check-in");capture("habit-water-past","Sample manual check-in")
        back()
        go("Details Hit protein goal (130 g)");capture("habit-detail-reference","130 g")
        # A new manual amount habit owns one target. Goals and Habits edit that
        # same target, and completion comes only from a declared actual amount.
        back();root=scroll_until(root,"+ Add habit");go("+ Add habit")
        tap(root,"Habit name");shell("input text Swimming")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();root=scroll_until(root,"Tracking mode");tap(root,"Tracking mode");root=wait_ui()
        go("Manual amount (numeric goal)")
        root=scroll_until(root,"Daily goal value");tap(root,"Daily goal value")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 1")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();root=scroll_until(root,"Goal unit (e.g. km, minutes, pages)");tap(root,"Goal unit (e.g. km, minutes, pages)");shell("input text km")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save")
        root=scroll_until(root,"Log amount for Swimming");go("Log amount for Swimming")
        root=scroll_until(root,"Log actual amount");go("Log actual amount");tap(root,"Actual amount (km)");shell("input text 0.5")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save")
        root=scroll_until(root,"Selected day");require(root,"0.5 km")
        assert any(n.get("text")=="Pending" for n in root.iter("node")), "Partial actual amount must not complete habit"
        assert not any(n.get("text")=="Mark completed" for n in root.iter("node")), "Numeric habit must not toggle completion"
        back();go("Quick add");go("Goals & Plan")
        root=scroll_until(root,"Swimming target, 1 km");require(root,"Swimming target, 1 km");go("Swimming target")
        tap(root,"Swimming target (km)")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 2")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save");root=scroll_until(root,"Swimming target, 2 km");require(root,"Swimming target, 2 km")
        go("Habits");go("Details Swimming");root=scroll_until(root,"0.5 / 2 km");require(root,"0.5 / 2 km")
        root=scroll_until(root,"Edit habit",up=True);go("Edit habit")
        root=scroll_until(root,"Daily goal value");tap(root,"Daily goal value")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 0.5")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save")
        root=scroll_until(root,"0.5 / 0.5 km");capture("habit-quantitative-sync","0.5 / 0.5 km");require(root,"Completed")
        go("Quick add");go("Goals & Plan");root=scroll_until(root,"Swimming target, 0.5 km");require(root,"Swimming target, 0.5 km")
        # The same actual amount and edited target must be visible in the weekly report.
        go("Profile");go("Reports");go("Weekly")
        root=scroll_until(root,"Habit report · Swimming",attempts=10)
        capture("habit-report-quantity","Habit report · Swimming")
        desc=require(root,"Habit report · Swimming").get("content-desc") or ""
        assert "1 completed of 1 scheduled" in desc and "100% of 1 observed outcomes" in desc,desc
        assert "Latest recorded 0.5 km" in desc and "Current daily target 0.5 km" in desc,desc
        # Remove the isolated created test habit, keeping all prior demo records.
        go("Habits");go("Details Swimming");root=scroll_until(root,"Edit habit",up=True);go("Edit habit")
        go("Delete habit");require(root,"Delete Swimming?");go("Delete")
    if contains_section("analytics"):
        go("Measure");go("Trends & History")
        root=scroll_until(root,"Weight · 7 days")
        capture("analytics","Weight · 7 days")
        root=scroll_until(root,"30 days",up=True)
        go("30 days");require(root,"Weight · 30 days")
        require(root,"90 days");require(root,"365 days")
        go("Custom date range");require(root,"Start date");require(root,"End date")
        go("Apply");require(root,"Custom range ·");require(root,"Weight chart. No point selected")
        go("30 days");require(root,"Weight chart. No point selected")
        go("Weight · 30 days · Select metric or source")
        require(root,"Metric and source")
        go("Manual weight");capture("manual-chart","Manual weight · 30 days")
        require(root,"Sample manual entries")
        go("Scale weight");scroll_selected("Scale weight");selected("Scale weight")
        go("BFR");require(root,"BFR · 30 days");require(root,"BFR chart. No point selected");scroll_selected("BFR")
        require(root,"24.8 %")
        go("Scale weight");scroll_selected("Scale weight");selected("Scale weight")
        # Home calories joins Protein on Nutrition, while Steps is the dedicated page.
        go("Home")
        root=scroll_until(root,"Calories, 920")
        tile=next(n for n in root.iter("node") if n.get("content-desc","").startswith("Calories,"))
        tap_node(tile);root=wait_ui();require(root,"Nutrition");require(root,"920 kcal")
        go("Home")
        root=scroll_until(root,"Steps, 8,420")
        tile=next(n for n in root.iter("node") if n.get("content-desc","").startswith("Steps,"))
        tap_node(tile);root=wait_ui()
        capture("steps-history","Today's steps");require(root,"8,420 steps")
        require(root,"105% of daily goal")
        go("Previous step period");require(root,"7,518 steps")
        go("Next step period");require(root,"8,420 steps")
        go("Weekly");require(root,"54,404 steps")
        require(root,"7 of 7 days")
        go("Monthly");require(root,"240,781 steps")
        require(root,"30 of 30 days")
        go("Daily");require(root,"8,420 steps")
        root=scroll_until(root,"Active calories burned");require(root,"Active calories burned")
        require(root,"No shared record")
        assert not any((n.get("text") or "")=="920 kcal" for n in root.iter("node")), "Food calories must not be presented as calories burned"
        root=scroll_until(root,"Steps trend");require(root,"Daily recorded steps · Last 7 days")
        root=scroll_until(root,"Daily step history");require(root,"Daily step history")
        root=scroll_until(root,"8,420 steps");require(root,"8,420 steps")
        root=scroll_until(root,"Select metric, Steps",up=True)
        go("Select metric, Steps");capture("metric-picker","Select metric")
        density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
        for label in ("Steps","Calories"):
            node=next(n for n in root.iter("node") if n.get("text")==label)
            x1,y1,x2,y2=map(int,re.findall(r"\d+",node.get("bounds")))
            assert y2-y1>=round(48*density)-1, "Choice row is smaller than 48dp: "+label
            if node.get("checkable")=="true":
                assert node.get("checked")==("true" if label=="Steps" else "false"),"Choice state changed: "+label
        go("Calories")
        capture("calories-history","Calories trend");require(root,"Today's calories");require(root,"920 kcal")
        root=scroll_until(root,"Daily calorie history");require(root,"Daily calorie history")
        root=scroll_until(root,"Open reports",up=True);go("Open reports");capture("reports","Weekly")
        def assert_report_habits():
            nonlocal root
            for name in ("Move 8,000+ steps","Hit protein goal (130 g)","Drink 2.0 L water","Sleep 7+ hours","5 min mindfulness"):
                label="Habit report · "+name
                root=scroll_until(root,label)
                desc=require(root,label).get("content-desc") or ""
                assert all(term in desc for term in ("completed of","scheduled","observed outcomes","missed","no data","pending")), "Incomplete habit outcome: "+desc
        go("Weekly");capture("weekly","Last 7 days")
        for title in ("Weight Trend","Steps Trend","Protein Trend","Calories Trend","Water Trend","Sleep Trend"):
            root=scroll_until(root,title);require(root,title)
        root=scroll_until(root,"Habit report · Move 8,000+ steps");capture("weekly-habits","Habit report · Move 8,000+ steps")
        assert_report_habits()
        root=scroll_until(root,"Monthly",up=True,attempts=10);go("Monthly");capture("monthly-report","Last 30 days")
        for title in ("Weight Trend","Steps Trend","Protein Trend","Calories Trend","Water Trend","Sleep Trend"):
            root=scroll_until(root,title);require(root,title)
        root=scroll_until(root,"Habit report · Move 8,000+ steps");capture("monthly-habits","Habit report · Move 8,000+ steps")
        assert_report_habits()
        # The approved graphs and summaries stay; only the two existing export
        # actions remain below them, without duplicate coverage/average panels.
        observed=set()
        for _ in range(8):
            observed.update((n.get("text") or "") for n in root.iter("node"))
            observed.update((n.get("content-desc") or "") for n in root.iter("node"))
            export_actions=[n.get("content-desc") or n.get("text") for n in root.iter("node")
                if n.get("clickable")=="true" and (n.get("content-desc") or n.get("text") or "").startswith("Export")]
            if set(export_actions)=={"Export report","Export data backup"}:break
            shell("input swipe 510 1770 510 530 390");root=wait_ui()
        assert sorted(export_actions)==["Export data backup","Export report"],"Reports footer must have exactly two export actions"
        assert not any(v in observed for v in ("Report coverage","Daily averages","Hide daily averages")),"Retired Reports coverage/averages controls remain"
        assert not any(re.fullmatch(r"HB-411 · \d+ recorded days",v) for v in observed),"Duplicate stand-alone scale coverage remains"
        capture("report-exports","Export data backup")
        go("Export report");require(root,"Export report");assert focused(),"Demo report export escaped FitTrack"
        go("Export data backup");require(root,"Export data backup");assert focused(),"Demo backup export escaped FitTrack"
        go("Quick add");go("Goals & Plan");capture("goals","Weight target")
        for label in ("Weight target","Steps target","Water target","Protein target","Sleep target","Calories target","Workout target"):
            root=scroll_until(root,label);require(root,label)
            assert not any((n.get("text") or "") in ("Today's plan","Daily energy budget","Goals completed","Target progress") for n in root.iter("node")), "Duplicate goal progress"
        require(root,"Workout target, Not set")
        capture("goals-targets","Workout target")
        root=scroll_until(root,"Weight target",up=True);require(root,"80.0 kg")
        go("Weight target");capture("target","Save");require(root,"Set due date");go("Cancel")
        root=scroll_until(root,"Workout target");go("Workout target");tap(root,"Workout target (minutes)")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 42")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save")
        root=scroll_until(root,"Workout target, 42 min");capture("goals-workout-target","Workout target, 42 min")
        go("Quick add");go("Workout");capture("goals-workout-shared","Goal 42 min")
        go("Profile")
    if contains_section("profile"):
        go("Profile")
        require(root,"Age, 32 years");require(root,"Height, 178 cm");require(root,"Sex, Male")
        pencils=[n for n in root.iter("node") if n.get("content-desc")=="Edit profile" and n.get("clickable")=="true"]
        assert len(pencils)==1, "Expected one Profile pencil edit action"
        assert not any(n.get("text")=="Edit profile" for n in root.iter("node")), "Large Edit profile text button remains"
        assert not any(n.get("text") in ("My Goal","Goals & Plan","Goals & plan") or (n.get("content-desc") or "").startswith("Goals & plan,") for n in root.iter("node")), "Old Profile goals control remains"
        go("Edit profile");capture("display-name","Edit profile")
        require(root,"Change profile photo")
        go("Change profile photo");require(root,"Edit profile");require(root,"Change profile photo")
        # Preserve the Display name assertion before scrolling to age.
        require(root,"Display name")
        # Change only the isolated demo profile and verify the actual save path.
        root=scroll_until(root,"Age (years)");tap(root,"Age (years)")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL; input text 33")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui()
        for label in ("Age (years)","Height (cm)","Sex","Female","Male","Not set","Save profile"):
            root=scroll_until(root,label);require(root,label)
        require(root,"Age, height and sex are used for future scale estimates")
        capture("scale-profile","Save profile")
        go("Save profile");require(root,"Age, 33 years")
        go("Edit profile");root=scroll_until(root,"Age (years)");tap(root,"Age (years)")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL; input text 32")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save profile");capture("profile-saved","FitTrack User")
        require(root,"Age, 32 years")
        assert not any(n.get("text") in ("Latest saved metrics","My progress") for n in root.iter("node")), "Duplicate Profile scale card remains"
        go("Measure");require(root,"Saved measurement · 89.60 kg")
        go("Profile");go("Settings");capture("settings","Appearance")
        # Actual persisted display preferences, not inert example-only rows.
        root=scroll_until(root,"Time format, AM/PM (App default)");go("Time format, AM/PM (App default)");go("24-hour")
        root=scroll_until(root,"Date format, Jan 23, 2025");go("Date format, Jan 23, 2025");go("YYYY-MM-DD")
        root=scroll_until(root,"Saved weight display, Kilograms");go("Saved weight display, Kilograms");go("Pounds")
        go("Measure");capture("settings-format-example","Saved measurement · 197.53 lb")
        require(root,"Last saved 2025-12-25 • 06:31")
        # Restore the sample defaults before subsequent ordinary reference tests.
        go("Profile");go("Settings")
        go("Time format, 24-hour");go("App default")
        go("Date format, 2025-01-23");go("App default")
        go("Saved weight display, Pounds");go("Kilograms")
        go("Measure");require(root,"Saved measurement · 89.60 kg")
        go("Profile");root=assert_card_target(root,"Data export & backup, Private local records")
        go("Data export & backup")
        capture("privacy","Restore Data");require(root,"Export Data")
        go("Export local data");require(root,"Restore Data");assert focused(), "Demo backup export escaped FitTrack"
        go("Restore scale & manual entries");require(root,"Export Data");assert focused(), "Demo restore escaped FitTrack"
        go("Close")
        go("Settings");go("Advanced scale diagnostics");capture("advanced","Scan 12 seconds");require(root,"Scale history import / export");back()
    if contains_section("sync"):
        # Both retained paths must work: the Profile tile and the header bell.
        go("Profile");root=assert_card_target(root,"Reminders, Local daily alerts")
        go("Reminders, Local daily alerts");require(root,"Weigh-in");back()
        go("Settings")
        assert not any(n.get("text")=="Notifications" or (n.get("content-desc") or "").startswith("Reminders, Configure local notifications") for n in root.iter("node")), "Duplicate Settings notification entry remains"
        go("Reminders");capture("reminders","Weigh-in")
        root=scroll_until(root,"Water");capture("reminders-water","Water")
        root=scroll_until(root,"Workout");capture("reminders-workout","Workout")
        # Add and edit isolated sample reminders, never create Android alarms.
        root=scroll_until(root,"+  Add reminder");go("+  Add reminder")
        capture("reminders-add","Activity or habit");require(root,"Demo preview only")
        assert not any(n.get("content-desc")=="Custom reminder name" for n in root.iter("node"))
        tap(root,"Reminder activity");root=wait_ui()
        visible={n.get("text") for n in root.iter("node")}
        assert "Steps" in visible and not {"Water","Workout","Weight","Sleep"} & visible,"Configured activities must not appear in Add reminder"
        go("Steps");go("Choose reminder time")
        # Android's native Material clock does not expose the supplied dialog
        # title in its hierarchy. Verify the actual clock controls and change
        # the hour via the observed radial accessibility target.
        capture("reminders-time-picker","Switch to text input mode for the time input.")
        require(root,"AM");require(root,"PM")
        tap(root,"9");root=wait_ui()
        assert any(n.get("text")=="9" for n in root.iter("node")) and any(n.get("text")=="00" for n in root.iter("node")), "Native clock did not select 9:00"
        go("OK")
        require(root,"Choose reminder time, 9:00 AM");go("Save")
        root=scroll_until(root,"Disable Steps");capture("reminders-preview-saved","Disable Steps");require(root,"9:00 AM")
        root=scroll_until(root,"+  Add reminder");go("+  Add reminder");tap(root,"Reminder activity");root=wait_ui()
        visible={n.get("text") for n in root.iter("node")}
        assert "Protein" in visible and "Steps" not in visible,"Configured Steps must be excluded"
        go("Custom");capture("reminders-custom","Custom reminder name")
        tap(root,"Custom reminder name");shell("input text Studio%spractice")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save")
        root=scroll_until(root,"Disable Studio practice");require(root,"Studio practice")
        root=scroll_until(root,"+  Add reminder");go("+  Add reminder");tap(root,"Reminder activity");root=wait_ui();go("Custom")
        tap(root,"Custom reminder name");shell("input text Studio%spractice")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save")
        require(root,"Custom reminder name") # duplicate leaves the form open
        go("Cancel")
        root=scroll_until(root,"+  Add reminder");go("+  Add reminder");tap(root,"Reminder activity");root=wait_ui()
        go("Habit · Move 8,000+ steps");go("Save")
        root=scroll_until(root,"Disable Move 8,000+ steps");require(root,"Move 8,000+ steps")
        root=scroll_until(root,"+  Add reminder");go("+  Add reminder");tap(root,"Reminder activity");root=wait_ui()
        visible={n.get("text") for n in root.iter("node")}
        assert "Habit · Move 8,000+ steps" not in visible,"Configured habit must be excluded by its stable identity"
        shell("input keyevent BACK");root=wait_ui();go("Cancel")
        for title in ("Disable Move 8,000+ steps","Disable Studio practice","Disable Steps"):
            root=scroll_until(root,title);go(title)
        back()
        go("Sync permissions");capture("sync","Sample data");require(root,"Demo session · no live sync")
        require(root,"Refresh records")
        def no_raw_source_ids():
            labels=" ".join((n.get("text") or "")+" "+(n.get("content-desc") or "") for n in root.iter("node"))
            assert not re.search(r"\bcom\.[A-Za-z0-9_.]+",labels), "Raw package identifier exposed on the main sync page"
            assert not any(word in labels for word in ("Tertiary","Sample connected","Heart Rate (Optional)")), "Invented device status/priority"
        no_raw_source_ids()
        for label in ("Activity & Steps","Nutrition, Open nutrition","Nutrition sources","Physical scale","Body metrics (Health Connect)","Sleep, Open sleep","Hydration","Advanced Diagnostics"):
            root=scroll_until(root,label);require(root,label);no_raw_source_ids()
        go("Advanced Diagnostics");capture("sync-diagnostics","Advanced Diagnostics")
        require(root,"Demo: sample store only");require(root,"Scale diagnostics");go("Close")
        root=scroll_until(root,"Nutrition sources",up=True);go("Nutrition sources");require(root,"Sample records only");go("Close")
        root=scroll_until(root,"Nutrition, Open nutrition",up=True);go("Nutrition");capture("nutrition","Energy")
        # The daily picker must remain, but the duplicate date immediately below
        # the Nutrition title is intentionally removed.
        day_label=f"{DEMO_DATE.strftime('%a')}, {DEMO_DATE.day} {DEMO_DATE.strftime('%b %Y')}"
        daily_dates=[n for n in root.iter("node") if n.get("content-desc")==day_label]
        assert len(daily_dates)==1 and daily_dates[0].get("clickable")=="true", "Nutrition date picker missing or duplicated"
        require(root,"Protein")
        root=scroll_until(root,"Protein target progress: 78 percent")
        capture("nutrition-protein-goal","Protein target progress: 78 percent")
        require(root,"Target 130.0 g")
        root=scroll_until(root,"Monthly",up=True)
        go("Monthly");capture("nutrition-monthly","days with records")
        require(root,DEMO_DATE.strftime("%B %Y"))
        assert not any(n.get("text")==DEMO_DATE.strftime("%b %Y") for n in root.iter("node")), "Duplicate Nutrition month heading remains"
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
        go("Nutrition options");go("More nutrients");capture("nutrition-daily-nutrients","More nutrients");go("Close")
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
        tap_node(tile);root=wait_ui();capture("sleep","Sleep Duration · 7h 20m · Target 7h 30m · Below goal · 98% of goal")
        go("Previous sleep day");require(root,"Sleep Duration · 7h 30m");require(root,"Goal met · 100% of goal")
        go("Next sleep day");require(root,"Sleep Duration · 7h 20m")
        go("Edit sleep goal");capture("sleep-goal-editor","Sleep target (hours)")
        tap(root,"Sleep target (hours)")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 8")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save");require(root,"Target 8h 00m")
        go("Quick add");go("Goals & Plan")
        root=scroll_until(root,"Sleep target, 8h 0m");require(root,"Sleep target, 8h 0m")
        go("Home")
        root=scroll_until(root,"7h 20m")
        tile=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith("Sleep,"))
        tap_node(tile);root=wait_ui();require(root,"Target 8h 00m")
        go("Edit sleep goal");tap(root,"Sleep target (hours)")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 7.5")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();go("Save");require(root,"Target 7h 30m")
        go("Monthly");capture("sleep-monthly","Monthly overview")
        require(root,"Goal met days · 8 of 23 recorded days");require(root,"15 below goal");require(root,"23 of 23 elapsed days recorded")
        go("Previous sleep month");require(root,"December 2024")
        go("Next sleep month");require(root,"January 2025")
        previous=DEMO_DATE-datetime.timedelta(days=1)
        date_label=f"{previous.strftime('%a')}, {previous.day} {previous.strftime('%b %Y')}"
        go(date_label+" · 7h 30m · Goal met")
        root=scroll_until(root,"Selected day: ");require(root,"7h 30m")
        go("Open selected sleep day");require(root,"Goal met · 100% of goal")
        go("Next sleep day");require(root,"Sleep Duration · 7h 20m")
        root=scroll_until(root,"Saved Sleep Logs");capture("sleep-history","Saved Sleep Logs")
        root=scroll_until(root,"Connected daily total · 7h 20m · Wearable (Demo)");require(root,"Connected daily total · 7h 20m · Wearable (Demo)")
        root=scroll_until(root,"Daily total only; sleep start and end times were not shared");require(root,"Daily total only; sleep start and end times were not shared")
        root=scroll_until(root,"Log sleep duration",up=True)
        go("Log sleep duration");capture("sleep-log-entry","Hours");require(root,"Save entry");back()
        go("Home");go("Daily timeline");capture("timeline","Timeline")
        assert not any(n.get("clickable")=="true" and n.get("content-desc") in ("All","Activity","Nutrition","Hydration","Sleep") for n in root.iter("node")), "Retired Timeline category pills remain"
        # Traverse the actual unfiltered list. All independent canonical demo
        # observations must remain, including three separate water logs and all
        # four imported meals. Reference-only duplicate overlays are not events.
        observed=set()
        for _ in range(12):
            observed.update(((n.get("content-desc") or "")+" "+(n.get("text") or "")).strip() for n in root.iter("node"))
            if any("Day Summary, view trends" in v for v in observed):break
            shell("input swipe 510 1770 510 530 390");root=wait_ui()
        actual_events=("6:30 AM, Weight, Sample HB-411","7:30 AM, Breakfast","7:45 AM, Strength training",
                       "8:15 AM, Water, Manual entry","11:10 AM, Water, Manual entry","12:20 PM, Lunch",
                       "2:14 PM, Water, Manual entry","3:45 PM, Snack","7:10 PM, Dinner")
        for event in actual_events:
            assert any(event in v for v in observed), "Independent Timeline record missing: "+event
        for overlay in ("7:30 AM, Weight, Manual entry","8:00 AM, Breakfast, Manual entry","10:45 PM, Sleep"):
            assert not any(overlay in v for v in observed), "Reference-only duplicate overlay remains: "+overlay
        assert not any("Source filter" in v or "View day" in v or "Recorded events only" in v for v in observed),"Duplicate Timeline info panel remains"
        capture("timeline-all-records","Day Summary, view trends")
        root=scroll_until(root,"Wearable (Demo)");require(root,"daily total, not an event time")
        root=scroll_until(root,"Day Summary, view trends",up=True)
        go("Day Summary, view trends");capture("timeline-day-summary","Steps trend");require(root,"8,420 steps")
        go("7D");root=scroll_until(root,"7 of 7 days recorded")
        root=scroll_until(root,"Select day summary metric, Steps",up=True)
        assert any(n.get("content-desc")=="Home" and n.get("selected")=="true" for n in root.iter("node")), "Home must remain selected before the day-summary picker"
        go("Select day summary metric, Steps");capture("timeline-metric-dropdown","Select metric");go("Calories")
        require(root,"Calories trend");require(root,"920 kcal")
        assert any(n.get("content-desc")=="Home" and n.get("selected")=="true" for n in root.iter("node")), "Home must remain selected after the day-summary metric choice"
        root=scroll_until(root,"7 of 7 days recorded")
        root=scroll_until(root,"Open reports",up=True);go("Open reports");require(root,"Last 7 days")
        back();require(root,"Calories trend")
        assert any(n.get("text")=="7D" and n.get("selected")=="true" for n in root.iter("node")),"Day Summary period reset after Reports"
        back();root=scroll_until(root,"Previous day",up=True);go("Previous day")
        previous=DEMO_DATE-datetime.timedelta(days=1)
        previous_label=f"{previous.strftime('%a')}, {previous.day} {previous.strftime('%b %Y')}"
        require(root,previous_label)
        root=scroll_until(root,"Day Summary, view trends");go("Day Summary, view trends")
        capture("timeline-previous-day-summary","7,518 steps");require(root,previous_label)
        go("Select day summary metric, Steps");go("Water intake (L)");require(root,"Water intake (L) trend");require(root,"2.0 L");require(root,previous_label)
        go("90D");assert any(n.get("text")=="90D" and n.get("selected")=="true" for n in root.iter("node"))
        go("1Y");assert any(n.get("text")=="1Y" and n.get("selected")=="true" for n in root.iter("node"))
        go("30D");assert any(n.get("text")=="30D" and n.get("selected")=="true" for n in root.iter("node"))
        back();root=scroll_until(root,"Next day",up=True);go("Next day")
        require(root,f"{DEMO_DATE.strftime('%a')}, {DEMO_DATE.day} {DEMO_DATE.strftime('%b %Y')}")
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
    for name in ("Weight","BMI","BFR","Body Water","Bone Mass","BMR","Protein Rate","Physical Age",
                 "Visceral Fat Index","Subcutaneous Fat","Fat Mass","Protein Mass","Obesity Level","Body Type",
                 "Obesity Index","Muscle Rate","Muscle Mass","Standard Weight","Weight Control","Lean Body Mass"):
        root=scroll_until(root,name+", not recorded")
        require(root,name+", not recorded")
    shot("measure-empty-grid-dark",root)
    root=choose(choose(root,"Quick add"),"Meal")
    time.sleep(2);root=wait_ui()
    shot("nutrition-real",root);require(root,"No meals for this day")
    root=choose(root,"Add meal");require(root,"Add Meal Photo");require(root,"Save entry")
    root=choose(root,"Cancel")
    root=choose(choose(root,"Nutrition options"),"Nutrition sources");shot("sources-real",root);require(root,"Allow nutrition access")
    shell("input keyevent BACK")
    return wait_ui()

def enter_demo(root):
    root=choose(choose(root,"Profile"),"Settings")
    return choose(root,"Start demo")

def assert_demo_home_profile(root,theme):
    shot("home-"+theme,root);require(root,"Daily habit consistency")
    nav_labels=("Home","Habits","Quick add","Measure","Profile")
    nav_nodes=[n for n in root.iter("node") if n.get("content-desc") in nav_labels and n.get("clickable")=="true"]
    nav_order=tuple(n.get("content-desc") for n in sorted(nav_nodes,key=lambda n:int(re.findall(r"\d+",n.get("bounds"))[0])))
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
    root=choose(root,"See all habits");require(root,"Daily Completion");require(root,"4/5")
    assert any(n.get("content-desc")=="Habits" and n.get("selected")=="true" for n in root.iter("node")), "Habits dock tab not selected"
    root=choose(root,"Home");require(root,"Daily habit consistency")
    root=choose(root,"Habits");require(root,"Daily Completion")
    root=choose(root,"Profile");shot("profile-"+theme,root);require(root,"FitTrack User")
    root=assert_card_target(root,"Settings, Privacy & more")
    root=assert_card_target(root,"Reminders, Local daily alerts")
    root=assert_card_target(root,"Data export & backup, Private local records")
    assert not any(n.get("text") in ("Latest saved metrics","My progress") for n in root.iter("node")), "Duplicate metrics card remains in Profile"
    root=choose(root,"Measure");require(root,"Saved measurement · 89.60 kg")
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
            root=choose(root,"Quick add");shot("quick-motion-dark",root);assert_quick_actions(root)
            root=choose(root,"Close quick add");require(root,"Daily habit consistency")
            shell("settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0")
        root=choose(root,"Exit demo");require(root,"No score")
        root=scroll_until(root,"Steps,")
        tile=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith("Steps,"))
        tap_node(tile);root=wait_ui();require(root,"Today's steps")
        assert not any("8,420 steps" in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node")), "Demo steps leaked into real session"
        root=scroll_until(root,"No shared record");require(root,"No shared record")
        root=choose(root,"Measure");root=scroll_until(root,"No saved measurements")
        require(root,"No saved measurements")
        if theme=="dark":
            shell("am force-stop "+PACKAGE);shell("wm size 900x1900");shell("settings put system font_scale 1.2")
            root=start();root=choose(root,"Quick add");shot("quick-small",root);require(root,"Meal")
            root=scroll_until(root,"Timeline");require(root,"Timeline")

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
    "measure": ("measure","measure-saved","measure-actions","measure-grid","measure-body-composition","measure-visceral-trend",
                "measure-weight-7-days","measure-weight-7-days-coverage",
                "measure-previous-point","measure-first-point","measure-body-metrics","measure-inline-demo","measure-inline-restored","history"),
    "body": ("body","body-dragged","body-hit","body-edit-preview","body-tape-history",
             "body-metrics","zoom","side","rear","reference","regions","selected","tape"),
    "quick": ("quick","meal-import","writers","meal","meal-saved","water","water-monthly","water-entries","water-entry","workout","workout-goal","workout-past","workout-entry","sleep-entry","manual-weight","manual-weight-saved"),
    "habits": ("habits","habits-list","habit-new","habits-week","habits-month","habit-detail","habit-range",
               "habit-selected-day","habit-colors","habit-edit","habit-water-past","habit-detail-reference","habit-quantitative-sync","habit-report-quantity"),
    "analytics": ("analytics","manual-chart","steps-history","metric-picker","calories-history","reports","weekly","weekly-habits","monthly-report","monthly-habits","report-exports",
                  "goals","goals-targets","target","goals-workout-target","goals-workout-shared"),
    "profile": ("display-name","scale-profile","profile-saved","settings","privacy","advanced"),
    "sync": ("reminders","reminders-water","reminders-workout","reminders-add","reminders-time-picker","reminders-preview-saved","reminders-custom","sync","sync-diagnostics","nutrition",
             "nutrition-protein-goal","nutrition-monthly","nutrition-monthly-day",
             "nutrition-daily-nutrients","nutrition-meal-detail","nutrition-meal-detail-reference"),
    "home": ("home","profile","sleep","sleep-goal-editor","sleep-monthly","sleep-history","sleep-log-entry","timeline","timeline-all-records","timeline-day-summary","timeline-metric-dropdown","timeline-previous-day-summary"),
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
            names.update(("home-empty-dark","measure-empty-dark","measure-empty-grid-dark","nutrition-real","sources-real"))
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
