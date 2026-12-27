#!/usr/bin/env python3
"""Exercise the signed release through visible controls on a disposable emulator."""


import argparse
import datetime
import hashlib
import gzip
import math
import pathlib
import tempfile
import re
import subprocess
import struct

import time
import xml.etree.ElementTree as ET
from workout_render_oracle import assert_same_paused_fit, meaningful_channel_changes
from framebuffer_png import decode_png_rgba, PNGTransportError
import body_render_fixture as body_fixture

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
    raise AssertionError("FitTrack is foreground but no stable accessibility hierarchy was obtained" if focused() else "FitTrack did not reach foreground")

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
def assert_steps_summary(root,expected_count,stacked=False):
    """Consolidated Steps hero: real accessibility bounds and no redundant cards."""
    def matched(prefix):
        n=visible_match(root,prefix)
        assert n is not None, "Missing visible Steps summary element: "+prefix
        return n
    def bounds(node):
        x1,y1,x2,y2=map(int,re.findall(r"-?\d+",node.get("bounds") or ""))
        assert x2>x1 and y2>y1,(node.get("content-desc"),(x1,y1,x2,y2))
        return x1,y1,x2,y2
    ring=matched("Steps total · ")
    assert expected_count in ring.get("content-desc",""),ring.get("content-desc")
    r=bounds(ring);info=bounds(matched("Activity sources and estimates"))
    assert abs((r[2]-r[0])-(r[3]-r[1]))<=2,"Steps ring must be square"
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    assert info[2]-info[0]>=round(48*density)-1 and info[3]-info[1]>=round(48*density)-1,"Info touch target below 48dp"
    if stacked and visible_match(root,"Calories, ") is None:
        # Large type wraps into a vertically stacked card. Scroll to both
        # adjacent metrics; each must still have positive visible bounds.
        root=scroll_until(root,"Calories, ")
    distance=bounds(matched("Distance, "));calories=bounds(matched("Calories, "))
    assert abs(distance[0]-calories[0])<=2 and abs(distance[2]-calories[2])<=2,"Distance and calories columns misaligned"
    assert distance[3]<=calories[1],"Distance and calories overlap"
    if not stacked:
        assert r[2]<=distance[0],"Steps ring overlaps metrics"
        assert info[3]<=distance[1],"Info target overlaps distance"
    for retired in ("Daily totals","From recorded steps","Walking calories (estimated)","Distance (all activity)"):
        assert not any((n.get("text") or "")==retired for n in root.iter("node")),"Retired Steps hero label: "+retired
    return root

def scroll_step_info(root,label,up=False):
    for _ in range(5):
        if visible_match(root,label) is not None:return root
        scrolls=[n for n in root.iter("node") if n.get("class")=="android.widget.ScrollView" and n.get("scrollable")=="true"]
        assert scrolls,"Source dialog scroll view unavailable"
        x1,y1,x2,y2=map(int,re.findall(r"\d+",scrolls[0].get("bounds")))
        x=(x1+x2)//2;inset=max(10,(y2-y1)//8)
        shell(f"input swipe {x} {y1+inset if up else y2-inset} {x} {y2-inset if up else y1+inset} 390")
        root=wait_ui()
    raise AssertionError("Missing source dialog label: "+label)

def assert_quick_actions(root):
    expected=("Meal","Water","Workout Stats","Workout","Sleep","Timeline","Goals & Plan")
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
def assert_shared_profile_header(root,required=False):
    """Every applicable full page keeps bell, manual sync and avatar aligned."""
    nodes=list(root.iter("node"))
    bell=[n for n in nodes if n.get("content-desc")=="Reminders" and n.get("clickable")=="true"]
    sync=[n for n in nodes if n.get("content-desc")=="Manual sync" and n.get("clickable")=="true"]
    avatar=[n for n in nodes if n.get("content-desc")=="Open profile" and n.get("clickable")=="true"]
    dock={n.get("content-desc") for n in nodes if n.get("clickable")=="true"}
    if not required:
        # Native modal overlays own their hierarchy; don't require/draw a
        # second header there. The external permission rationale is private.
        if not bell and not sync and not avatar and not {"Home","Habits","Quick add","Measure","Profile"}.issubset(dock):return
        if not avatar and any(n.get("text")=="Read-only access" for n in nodes):return
    assert len(bell)==len(sync)==len(avatar)==1,"Expected one common header bell, manual sync and profile avatar"
    assert any(n.get("text")=="FITTRACK" for n in nodes),"Shared header brand must be FITTRACK"
    assert not any(n.get("text")=="FITTRACK AI" for n in nodes),"Retired AI header suffix remains"
    bb,sb,ab=[tuple(map(int,re.findall(r"\d+",n.get("bounds","")))) for n in (bell[0],sync[0],avatar[0])]
    bounds=(bb,sb,ab)
    assert all(len(q)==4 and q[2]>q[0] and q[3]>q[1] for q in bounds),bounds
    assert bb[2]<=sb[0]+1 and sb[2]<=ab[0]+1,"Header icons not in bell/sync/profile order"
    centers=[q[1]+q[3] for q in bounds]
    assert max(centers)-min(centers)<=4,"Header icons do not share the same vertical center"
    widths=[q[2]-q[0] for q in bounds];heights=[q[3]-q[1] for q in bounds]
    assert max(widths)-min(widths)<=2 and max(heights)-min(heights)<=2,"Header touch targets are not balanced"
    if required:
        density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
        assert min(widths+heights)>=round(48*density)-1,"All header actions must be accessible 48dp targets"
    return bounds


def assert_metric_inline_icon(root,title,prefix):
    """The decorative metric icon is visibly beside its label, not an info button."""
    card=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith(prefix))
    b=tuple(map(int,re.findall(r"\d+",card.get("bounds"))))
    candidates=[]
    for n in root.iter("node"):
        if (n.get("text") or "")!=title:continue
        q=tuple(map(int,re.findall(r"\d+",n.get("bounds") or "")))
        if len(q)==4 and b[0]<=q[0]<q[2]<=b[2] and b[1]<=q[1]<q[3]<=b[3]:candidates.append(q)
    assert len(candidates)==1,"Missing exact metric heading "+title
    x,y,_,_=candidates[0];density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    icon=round(18*density);gap=round(4*density)
    rect=(x-icon-gap,y,x-gap,y+icon)
    assert b[0]<=rect[0]<rect[2]<=b[2] and b[1]<=rect[1]<rect[3]<=b[3],"Inline icon does not fit metric header"
    pixels=animation_pixels(rect)
    saturated=sum(max(r,g,b)-min(r,g,b)>=35 for r,g,b in zip(pixels[0::4],pixels[1::4],pixels[2::4]))
    assert saturated>=8,"Metric icon not visibly beside label: "+title
    print("Actual inline metric icon",title,rect,saturated,"colored pixels",flush=True)


def assert_measure_delta_color(root,label,color):
    """Read actual arrow label glyph pixels, not a synthetic palette proof."""
    root=scroll_until(root,label)
    node=exact_control(root,label)
    bounds=tuple(map(int,re.findall(r"\d+",node.get("bounds"))))
    pixels=animation_pixels(bounds)
    red=green=0
    for r,g,b in zip(pixels[0::4],pixels[1::4],pixels[2::4]):
        red+=r>=g+22 and r>=b+15
        green+=g>=r+22 and g>=b+12
    target,other=(green,red) if color=="green" else (red,green)
    assert target>=10 and target>other*3, f"Actual Measure delta {label} missing {color} text; red={red}, green={green}"
    print("Actual Measure delta",label,color,"glyph pixels",target,flush=True)
    return root


def assert_header_visual_balance(root):
    """Representative actual framebuffer proof of balanced glyph dimensions."""
    bounds=assert_shared_profile_header(root,True)
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    visual=[]
    for x1,y1,x2,y2 in bounds:
        w=x2-x1;h=y2-y1;pixels=animation_pixels((x1,y1,x2,y2))
        # Header background is flat within each touch target. Use four inset
        # corners to derive its local color, then bound the actual artwork.
        corners=[tuple(pixels[(y*w+x)*4:(y*w+x)*4+3]) for x,y in ((2,2),(w-3,2),(2,h-3),(w-3,h-3))]
        bg=tuple(sorted(c[i] for c in corners)[1] for i in range(3))
        foreground=[]
        for y in range(h):
            for x in range(w):
                q=pixels[(y*w+x)*4:(y*w+x)*4+3]
                if max(abs(q[i]-bg[i]) for i in range(3))>30:foreground.append((x,y))
        assert len(foreground)>50,"Missing visible shared header glyph"
        loX=min(x for x,y in foreground);hiX=max(x for x,y in foreground)
        loY=min(y for x,y in foreground);hiY=max(y for x,y in foreground)
        visual.append((hiX-loX+1,hiY-loY+1,y1+(loY+hiY)/2))
    assert all(min(v[:2])>=round(12*density) for v in visual),"Header glyph too small"
    assert max(v[2] for v in visual)-min(v[2] for v in visual)<=round(4*density),"Header glyph visual centers are visibly misaligned"
    sizes=[max(v[:2])/density for v in visual]
    # Bell/sync are paths within 20dp artwork boxes; the avatar is a 30dp
    # circular badge. Actual old bell path measured ~14.5x17.1dp, so check
    # the intended artwork bounds rather than demand identical path extents.
    assert all(14<=v<=24 for v in sizes[:2]) and abs(sizes[0]-sizes[1])<=5 and 26<=sizes[2]<=34,"Header icon artwork sizes do not match balanced 20/20/30dp design"
    print("Header actual glyph bounds/center",visual,flush=True)


def validated_framebuffer_screencap():
    """Read the same framebuffer via lossless PNG, retrying only transport.

    Never replay an input or compare a partial frame. Full decoded RGBA and
    exact display dimensions are validated before the existing pixel oracle.
    """
    match=re.findall(r"\d+x\d+",read_shell("wm size"))
    assert match,"Cannot verify Android framebuffer dimensions"
    expected=tuple(map(int,match[-1].split("x")))
    reason="No PNG framebuffer payload"
    for attempt in range(3):
        try:
            png=adb("exec-out","screencap","-p",stdout=subprocess.PIPE,timeout=25).stdout
            pixels,width,height=decode_png_rgba(png,expected)
            return pixels,width,height,0
        except (PNGTransportError,subprocess.CalledProcessError,subprocess.TimeoutExpired) as exc:
            reason=str(exc)
            print(f"Invalid/incomplete PNG framebuffer: {reason}; read-only capture attempt {attempt+1}/3",flush=True)
            if attempt<2:
                # Wait for ADB transport to reconnect; never send an input,
                # repeat a test action or suppress a real assertion failure.
                try:adb("wait-for-device",timeout=10)
                except (subprocess.CalledProcessError,subprocess.TimeoutExpired):pass
                time.sleep(.15)
    raise AssertionError(reason)


def raw_header_strip(top, bottom):
    """Read actual framebuffer pixels, not accessibility clipping alone."""
    pixels,width,height,offset=validated_framebuffer_screencap()
    assert 0<=top<bottom<=height,(width,height,top,bottom)
    return pixels[offset+top*width*4:offset+bottom*width*4]

def assert_habit_scroll_header(root,title,anchor,evidence):
    """Exercise actual partial scroll in each habit page; the sticky header's
    entire visual band must remain pixel-identical, and hit bounds must not overlap.
    Return the page at its original top for the remaining navigation checks.
    """
    def rect(node):
        bounds=re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds",""))
        assert bounds is not None, f"Invalid bounds: {node.get('bounds')}"
        return tuple(map(int,bounds.groups()))
    def layout(view):
        assert_shared_profile_header(view,True)
        profile=next(n for n in view.iter("node") if n.get("content-desc")=="Open profile" and n.get("clickable")=="true")
        scroll=next(n for n in view.iter("node") if n.get("class")=="android.widget.ScrollView" and n.get("scrollable")=="true")
        b=rect(profile);viewport=rect(scroll)
        assert b[3]<=viewport[1],f"{title}: header and scroll viewport overlap"
        for n in scroll.iter("node"):
            if not (n.get("text") or n.get("content-desc") or n.get("clickable")=="true"):continue
            x1,y1,x2,y2=rect(n)
            if x1<x2 and y1<y2:
                assert y1>=viewport[1],f"{title}: scrolling node over header: {n.attrib}"
        return b,viewport,scroll
    header,viewport,scroll=layout(root)
    heading=next(n for n in scroll.iter("node") if n.get("text")==title)
    marker=next(n for n in scroll.iter("node") if n.get("text")==anchor)
    before_heading=rect(heading);before_marker=rect(marker)
    assert before_heading[1]>=viewport[1] and before_marker[1]>before_heading[3]
    reference=raw_header_strip(header[1],header[3])
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    # Slow partial swipe deliberately moves the heading through the viewport
    # boundary. Starting in the padding gutter avoids toggling habit controls.
    x=viewport[0]+round(5*density)
    y=(viewport[1]+viewport[3])//2
    delta=round(46*density)
    shell(f"input swipe {x} {y} {x} {y-delta} 420")
    root=wait_ui()
    after_header,after_viewport,after_scroll=layout(root)
    moved=next(n for n in after_scroll.iter("node") if n.get("text")==anchor)
    after_marker=rect(moved)
    assert before_marker[1]-after_marker[1]>=round(15*density),f"{title}: regression swipe did not actually scroll"
    assert before_heading[1]-(before_marker[1]-after_marker[1])<viewport[1],f"{title}: heading never crossed the clip boundary"
    assert header==after_header and viewport==after_viewport,f"{title}: fixed header/viewport moved on scroll"
    assert reference==raw_header_strip(header[1],header[3]),f"{title}: scrolling content painted over the global header"
    print(f"{title}: verified stationary header pixels and non-overlapping accessible bounds during real scroll",flush=True)
    # Save the scrolled state as a matching PNG/XML evidence pair.
    shot(evidence,root)
    page_swipe(root,up=True)
    restored=wait_ui()
    _,_,restored_scroll=layout(restored)
    restored_heading=next(n for n in restored_scroll.iter("node") if n.get("text")==title)
    assert rect(restored_heading)==before_heading,f"{title}: could not restore initial scroll position"
    return restored

def shot(name, root):
    if not name.startswith("baseline-49-"):assert_shared_profile_header(root)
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
        page_swipe(root)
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

def assert_compact_dialog_actions(root,positive):
    """Verify visible Cancel/Save controls, equal size and actual 10dp separation."""
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    bounds=[]
    for label in ("Cancel",positive):
        candidates=[]
        for node in root.iter("node"):
            if label not in (node.get("text"),node.get("content-desc")) or node.get("clickable")!="true":continue
            coords=tuple(map(int,re.findall(r"-?\d+",node.get("bounds") or "")))
            if len(coords)==4 and coords[2]>coords[0] and coords[3]>coords[1]:candidates.append(coords)
        assert len(candidates)==1, "Expected one visible dialog action: "+label+" "+str(candidates)
        bounds.append(candidates[0])
    a,b=bounds
    font_scale=float(read_shell("settings get system font_scale").strip().replace("null","1.0"))
    for x1,y1,x2,y2 in bounds:
        assert x2-x1>=round(48*density)-1 and y2-y1>=round(48*density)-1,"Dialog target smaller than 48dp"
        if font_scale<=1.15:assert y2-y1<=round(60*density)+1,"Dialog action has excessive height"
    horizontal=a[2]<=b[0] and abs(a[1]-b[1])<=2 and abs(a[3]-b[3])<=2
    if horizontal:
        assert abs((a[2]-a[0])-(b[2]-b[0]))<=2,"Dialog actions not equally wide"
        gap=(b[0]-a[2])/density
    else:
        assert a[3]<=b[1] and abs(a[0]-b[0])<=2 and abs(a[2]-b[2])<=2,"Dialog actions overlap or misalign"
        gap=(b[1]-a[3])/density
    assert 7.5<=gap<=12.5, "Dialog action gap outside 8–12dp: "+str(gap)

def page_swipe(root,up=False):
    # The active planner header can wrap for long routine names. Its real
    # scroll viewport starts lower than our general fixed y=530 gesture.
    # Swipe only inside the measured body, never the pinned title/footer.
    if all(visible_match(root,label) is not None for label in ("Discard workout","Finish workout")):
        regions=[]
        for n in root.iter("node"):
            if n.get("class")!="android.widget.ScrollView" or n.get("scrollable")!="true":continue
            match=re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]",n.get("bounds") or "")
            if match is None:continue
            x1,y1,x2,y2=map(int,match.groups())
            if 0<=x1<x2 and 0<=y1<y2 and y2-y1>=100:
                regions.append((x1,y1,x2,y2))
        if regions:
            x1,y1,x2,y2=max(regions,key=lambda b:(b[2]-b[0])*(b[3]-b[1]))
            x=(x1+x2)//2
            inset=round((y2-y1)*.12)
            top,bottom=y1+inset,y2-inset
            shell(f"input swipe {x} {top if up else bottom} {x} {bottom if up else top} 390")
            return
    model=visible_match(root,"Interactive body model. Rotate by dragging")
    x=510
    if model is not None:
        model_left=int(re.findall(r"\d+",model.get("bounds"))[0])
        density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
        # BodyPageUi has 9dp outer and 6dp inner padding. This gutter belongs
        # to the ScrollView rather than the GL view, so it genuinely scrolls.
        x=max(round(10*density),model_left-round(3*density))
    shell(f"input swipe {x} {530 if up else 1770} {x} {1770 if up else 530} 390")

def scroll_to_control(root,label,up=False,attempts=10):
    for _ in range(attempts+1):
        for n in root.iter("node"):
            if label in (n.get("text"),n.get("content-desc")):
                coords=list(map(int,re.findall(r"\d+",n.get("bounds",""))))
                if len(coords)==4 and coords[2]-coords[0]>30 and coords[3]-coords[1]>30 and n.get("clickable")=="true":
                    return root
        page_swipe(root,up)
        root=wait_ui()
    raise AssertionError("Expected exact visible clickable control: "+label)

def scroll_until(root,text,up=False,attempts=6):
    """Find an actually visible assertion without tapping it."""
    for attempt in range(attempts+1):
        if visible_match(root,text) is not None:
            return root
        if attempt==attempts:break
        page_swipe(root,up)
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
        f"{today-datetime.timedelta(days=2)} 06:30:00 | 83.75 kg | BMI 25.0 | Fat 24.0% | Water 54.0%"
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

def import_synthetic_body_model(root,continuous=False):
    """Generate a tiny abstract FTAB fixture; never access licensed artist assets."""
    name="fittrack-test-seams-v3.ftab.gz" if continuous else "fittrack-test-model.ftab.gz"
    # 14 colored-region triangles with distinct y locations; the dimensions
    # and values are synthetic and do not describe any real person's anatomy.
    with tempfile.TemporaryDirectory() as d:
        fixture=pathlib.Path(d)/name
        if continuous:
            body_fixture.write_v3(fixture)
        else:
            with gzip.open(fixture,"wb") as output:
                output.write(struct.pack(">5i",0x46544142,1,42,14,3))
                for variant in range(3):
                    output.write(struct.pack(">8f",40,100,80+10*variant,105,35,17,60,40))
                    for region in range(14):
                        cy=24000-region*3400
                        for x,y,z in ((1500,cy-600,3000),(5500,cy-600,3000),(3500,cy+600,3000)):
                            output.write(struct.pack(">3h3b",x,y,z,0,0,127))
                for region in range(14):
                    output.write(struct.pack(">3i2B",3*region,3*region+1,3*region+2,region,2 if region==3 else 0))
        shell("mkdir -p /sdcard/Download")
        adb("push",str(fixture),"/sdcard/Download/"+name)
    root=scroll_to_control(root,"Select areas")
    root=choose(root,"Select areas")
    # Document picker is a separate package; do not use choose/wait_ui for this transition.
    tap_node(require(root,"Import body model"))
    picker=wait_document_ui()
    file_node=doc_node(picker,name)
    if file_node is None:
        picker=picker_downloads(picker)
        file_node=doc_node(picker,name)
    assert file_node is not None,"Synthetic FTAB not visible in Android file picker"
    tap_node(file_node)
    for _ in range(12):
        root=wait_ui()
        if visible_match(root,"Private sculpt. Drag horizontally to rotate") is not None:break
    require(root,"Private sculpt. Drag horizontally to rotate")
    shell("rm -f /sdcard/Download/"+name)
    return root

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

def save_water(root,amount,baseline=False,unit="L"):
    root=choose(choose(root,"Quick add"),"Water")
    entered=amount
    if not baseline:
        root=choose(root,"Log custom water amount")
        require(root,"Water unit")
        if unit=="L":
            root=choose(root,"Water unit");root=choose(root,"L")
        else:
            from decimal import Decimal
            entered=format(Decimal(amount)*1000,"f").rstrip("0").rstrip(".") if "." in format(Decimal(amount)*1000,"f") else format(Decimal(amount)*1000,"f")
    tap(root,"Water (L)" if baseline else "Water amount");time.sleep(.5)
    shell("input text "+entered);time.sleep(.5)
    if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
    root=wait_ui();require(root,entered)
    root=choose(root,"Save entry")
    root=open_manual_entries(root,baseline=baseline)
    require(root,"Manual entries")
    return scroll_until(root,amount+"0 L" if amount=="0.5" else amount+" L")

def exact_control(root,label,require_clickable=False):
    """Exact visible actionable control, avoiding incidental text matches."""
    for n in root.iter("node"):
        if label not in (n.get("text"),n.get("content-desc")):continue
        rect=re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]",n.get("bounds",""))
        if rect is None:continue
        x1,y1,x2,y2=map(int,rect.groups())
        if x1<0 or y1<0 or x2<=x1 or y2<=y1 or n.get("enabled")=="false":continue
        if require_clickable and n.get("clickable")!="true":continue
        return n
    raise AssertionError("Expected exact visible control "+label)


def native_button(root,label):
    # Untinted framework buttons can be upper-case in light mode (e.g. AI
    # Share's CANCEL); enforce exact case-folded Button and clickability.
    matches=[n for n in root.iter("node") if
             n.get("class")=="android.widget.Button" and n.get("clickable")=="true" and
             n.get("enabled")!="false" and (n.get("text") or "").casefold()==label.casefold()]
    assert len(matches)==1,"Expected unique visible native button "+label
    bounds=tuple(map(int,re.findall(r"\d+",matches[0].get("bounds",""))))
    assert len(bounds)==4 and bounds[2]>bounds[0] and bounds[3]>bounds[1]
    tap_node(matches[0])
    return wait_ui()


def replace_field(root,label,value):
    """Use the visible editable field, replacing the existing value via input."""
    fields=[n for n in root.iter("node") if n.get("class")=="android.widget.EditText" and
         label in (n.get("content-desc"),n.get("text"),n.get("hint"))]
    assert len(fields)==1,"Expected unique editable field: "+label
    field=fields[0]
    tap_node(field)
    # Replace default text (e.g. 3 sets or 90 seconds), don't append.
    keys=" KEYCODE_DEL"*len(field.get("text") or "")
    shell("input keyevent KEYCODE_MOVE_END"+keys)
    assert re.fullmatch(r"[A-Za-z0-9 ._-]+",str(value)),value
    shell("input text "+str(value).replace(" ","%s"))
    return wait_ui()


def close_input():
    if "mInputShown=true" in read_shell("dumpsys input_method"):
        shell("input keyevent BACK")
    return wait_ui()


def save_legacy_workout(root):
    """Use Build 49's actual manual Workout form before the in-place upgrade."""
    root=choose(choose(root,"Quick add"),"Workout")
    root=replace_field(root,"Name","Legacy QA Workout")
    root=replace_field(root,"Duration (minutes)","17")
    root=close_input()
    require(root,"Legacy QA Workout")
    root=choose(root,"Save entry")
    root=open_manual_entries(root,baseline=True)
    root=scroll_until(root,"Legacy QA Workout")
    require(root,"17.00 min")
    return root


def assert_legacy_workout(root):
    root=choose(choose(root,"Home"),"Quick add")
    root=choose(root,"Workout Stats")
    root=scroll_until(root,"Legacy QA Workout, 17 min")
    matches=[n for n in root.iter("node") if (n.get("content-desc") or "").startswith("Legacy QA Workout, 17 min,")]
    assert len(matches)==1,"Original workout detail missing or duplicated"
    require(root,"Legacy QA Workout, 17 min")
    return root


def airplane_mode(enabled):
    # This changes only the disposable emulator. Verify connectivity rather
    # than trusting the toolbar icon; assets must decode without data service.
    if enabled:
        shell("cmd connectivity airplane-mode enable; svc wifi disable; svc data disable")
        for _ in range(12):
            setting=read_shell("settings get global airplane_mode_on").strip()
            connections=read_shell("dumpsys connectivity")
            default=re.search(r"(?mi)^\s*Active default network:\s*(\S+)",connections)
            if setting=="1" and default and default.group(1).lower() in ("none","null","-1"):
                print("Emulator offline: airplane mode enabled, no default network",flush=True)
                return
            time.sleep(.3)
        raise AssertionError("No-network precondition could not be established")
    shell("cmd connectivity airplane-mode disable; svc wifi enable; svc data enable")


def animation_pixels(bounds):
    """Read only the animated ImageView's actual framebuffer region."""
    x1,y1,x2,y2=bounds
    pixels,width,height,offset=validated_framebuffer_screencap()
    assert 0<=x1<x2<=width and 0<=y1<y2<=height,(bounds,width,height)
    return b"".join(pixels[offset+(y*width+x1)*4:offset+(y*width+x2)*4]
                    for y in range(y1,y2))


def assert_guide_icon(root,playing):
    """The only playback control is a compact, accessible header icon."""
    label="Pause animation" if playing else "Play animation"
    title=exact_control(root,"Exercise guide")
    icon=exact_control(root,label,require_clickable=True)
    a,b=(tuple(map(int,re.findall(r"\d+",n.get("bounds")))) for n in (title,icon))
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    assert round(44*density)-2<=b[2]-b[0]<=round(56*density)+2 and b[3]-b[1]>=round(44*density)-2,"Playback must be a compact tappable icon"
    assert a[2]<=b[0]+2 and max(a[1],b[1])<min(a[3],b[3]),"Playback icon not at right of guide header"
    assert not any(n.get("text") in ("Play animation","Pause animation","Catalog credits") for n in root.iter("node")),"Retired full-width guide action remains"
    return icon


def full_animation_image(root,label):
    """Reveal the enlarged actual image, including when the active header has
    consumed part of the viewport. Do not compare a clipped sliver."""
    root=scroll_until(root,label)
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    minimum=round(210*density)-2
    for _ in range(4):
        n=exact_control(root,label)
        bounds=tuple(map(int,re.findall(r"\d+",n.get("bounds"))))
        x1,y1,x2,y2=bounds
        if x2-x1>120 and y2-y1>=minimum:return root,bounds
        scroll=next((n for n in root.iter("node") if n.get("class")=="android.widget.ScrollView" and n.get("scrollable")=="true"),None)
        assert scroll is not None,"Expanded guide is clipped or undersized: "+str(bounds)
        sx1,sy1,sx2,sy2=map(int,re.findall(r"\d+",scroll.get("bounds")))
        distance=min(max(minimum-(y2-y1)+round(9*density),round(45*density)),(sy2-sy1)//2)
        x=(sx1+sx2)//2
        if y2>=sy2-8:
            start=sy1+int((sy2-sy1)*.8);finish=start-distance
        else:
            start=sy1+int((sy2-sy1)*.2);finish=start+distance
        shell(f"input swipe {x} {start} {x} {finish} 260")
        root=wait_ui()
    raise AssertionError("Expanded guide could not be fully shown: "+label)


def assert_guide_motion(bounds,exercise_id,playing):
    assert focused(),"Unexpected overlay during exercise playback"
    first=animation_pixels(bounds);changed=0
    for _ in range(5 if playing else 3):
        time.sleep(.31)
        frame=animation_pixels(bounds)
        changed=max(changed,meaningful_channel_changes(first,frame) if playing else sum(a!=b for a,b in zip(first,frame)))
        if playing and changed>=len(first)*.005:break
    if playing:
        assert changed>=len(first)*.005,"Static or frozen exercise illustration: "+exercise_id
    else:
        assert changed<len(first)*.0005,"Paused exercise animation is still moving: "+exercise_id
    assert focused(),"Unexpected overlay during exercise playback"
    print("Verified actual offline animation motion:" if playing else "Verified paused animation:",exercise_id,changed,"channel bytes above 4/255" if playing else "raw changed channel bytes",flush=True)


def assert_animation(root,exercise_id,pause_resume=False,verify_license=False):
    """Actual offline animated WebP, autoplay, expanded preview and compact
    playback control. Optionally prove pause/resume and visible source/license."""
    root=scroll_until(root,"Exercise guide")
    icon=assert_guide_icon(root,True)
    label="Exercise animation · "+exercise_id
    image=visible_match(root,label)
    if image is not None:
        assert int(re.findall(r"\d+",icon.get("bounds"))[3])<=int(re.findall(r"\d+",image.get("bounds"))[1])+2,"Playback icon is not above the preview"
    root,bounds=full_animation_image(root,label)
    # The first observed motion requires no user tap, even with CI system
    # animations disabled. All five representative assets retain this proof.
    assert_guide_motion(bounds,exercise_id,True)
    if pause_resume:
        root=scroll_to_control(root,"Pause animation",up=True)
        root=choose(root,"Pause animation")
        assert_guide_icon(root,False)
        root,bounds=full_animation_image(root,label)
        assert_guide_motion(bounds,exercise_id,False)
        root=scroll_to_control(root,"Play animation",up=True)
        root=choose(root,"Play animation")
        assert_guide_icon(root,True)
        root,bounds=full_animation_image(root,label)
        assert_guide_motion(bounds,exercise_id,True)
    credit_label="Illustration by Laurent Wu · CC BY 4.0 · View license and source"
    root=scroll_until(root,credit_label)
    credit=exact_control(root,credit_label,require_clickable=True)
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    credit_bounds=tuple(map(int,re.findall(r"\d+",credit.get("bounds",""))))
    assert len(credit_bounds)==4 and credit_bounds[2]-credit_bounds[0]>100 and credit_bounds[3]-credit_bounds[1]>=round(11*density)-2,"Exercise media attribution is not legible"
    assert not any(n.get("text") in ("Play animation","Pause animation","Catalog credits") or n.get("content-desc")=="Catalog credits" for n in root.iter("node"))
    if verify_license:
        root=choose(root,credit_label)
        require(root,"Exercise illustration license")
        require(root,"https://github.com/laurentwu/open-exercises-dataset")
        require(root,"https://creativecommons.org/licenses/by/4.0")
        root=native_button(root,"Done")
    return root


def fullscreen_image(root,exercise_id,percent):
    label=f"Fullscreen exercise animation · {exercise_id} · Zoom {percent}%"
    root=scroll_until(root,label)
    n=exact_control(root,label)
    bounds=tuple(map(int,re.findall(r"\d+",n.get("bounds"))))
    assert len(bounds)==4 and bounds[2]-bounds[0]>120 and bounds[3]-bounds[1]>120,bounds
    return root,bounds


def assert_fullscreen_zoom(root,exercise_id,theme,context,from_below=False,observe_fit=None):
    """Open the actual guide image, zoom its paused rendered frame, reset to
    fit, resume motion, and close without replacing the underlying page."""
    label="Exercise animation · "+exercise_id
    root=scroll_until(root,label,up=from_below)
    root,inline_bounds=full_animation_image(root,label)
    image=exact_control(root,label,require_clickable=True)
    tap_node(image)
    root=wait_ui()
    exact_control(root,"Close zoom",require_clickable=True)
    exact_control(root,"Pause animation",require_clickable=True)
    root,bounds=fullscreen_image(root,exercise_id,100)
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    assert bounds[3]-bounds[1]>inline_bounds[3]-inline_bounds[1]+round(40*density),"Full-screen preview is not larger than inline"
    assert_guide_motion(bounds,exercise_id,True)
    root=choose(root,"Pause animation")
    exact_control(root,"Play animation",require_clickable=True)
    root,bounds=fullscreen_image(root,exercise_id,100)
    assert_guide_motion(bounds,exercise_id,False)
    fit_pixels=animation_pixels(bounds)
    if observe_fit is not None:observe_fit(root,bounds,"fit")
    shot("workout-guide-fullscreen-fit-"+context+"-"+theme,root)
    root=choose(root,"Zoom in")
    root,zoomed=fullscreen_image(root,exercise_id,125)
    assert zoomed==bounds,"Zoom should transform the image, not resize the screen viewport"
    exact_control(root,"Play animation",require_clickable=True)
    assert_guide_motion(zoomed,exercise_id,False)
    zoom_pixels=animation_pixels(zoomed)
    changed=sum(a!=b for a,b in zip(fit_pixels,zoom_pixels))
    significant=meaningful_channel_changes(fit_pixels,zoom_pixels)
    print("Fullscreen zoom paused fit-to-125% raw changed channel bytes:",changed,"of",len(fit_pixels),"above 4/255:",significant,flush=True)
    assert significant>=len(fit_pixels)*.005,"Zoom control changed its label but not the paused rendered image"
    shot("workout-guide-fullscreen-"+context+"-"+theme,root)
    root=choose(root,"Reset zoom")
    root,reset=fullscreen_image(root,exercise_id,100)
    assert reset==bounds,"Reset fit changed the full-screen viewport"
    exact_control(root,"Play animation",require_clickable=True)
    assert_guide_motion(reset,exercise_id,False)
    restored=animation_pixels(reset)
    if observe_fit is not None:observe_fit(root,reset,"reset")
    shot("workout-guide-fullscreen-reset-"+context+"-"+theme,root)
    assert_same_paused_fit(fit_pixels,restored,bounds[2]-bounds[0],bounds[3]-bounds[1])
    root=choose(root,"Play animation")
    exact_control(root,"Pause animation",require_clickable=True)
    root,bounds=fullscreen_image(root,exercise_id,100)
    assert_guide_motion(bounds,exercise_id,True)
    root=choose(root,"Close zoom")
    assert not any((n.get("content-desc") or "").startswith("Fullscreen exercise animation ·") for n in root.iter("node")),"Full-screen guide remained open"
    root=scroll_until(root,label,up=from_below)
    root,inline_bounds=full_animation_image(root,label)
    assert_guide_motion(inline_bounds,exercise_id,True)
    return root


WORKOUT_QA_PLAN="QA Bench and Row"
WORKOUT_QA_REAL="QA Real Bench"
WORKOUT_DEMOS=(
    ("Barbell Bench Press","barbell-bench-press","Barbell"),
    ("Smith Machine Squat","smith-machine-squat","Smith machine"),
    ("Leg Press","leg-press","Machine"),
    ("Lat Pulldown","lat-pulldown","Cable machine"),
    ("Rowing Machine","rowing-machine","Rowing machine"),
)


def open_workout_planner(root):
    root=choose(root,"Home")
    root=choose(choose(root,"Quick add"),"Workout")
    require(root,"Train with purpose")
    assert_shared_profile_header(root)
    return root


def workout_search(root,name):
    root=replace_field(root,"Search exercises",name)
    root=close_input()
    root=scroll_until(root,"Exercise details: "+name)
    assert not any(n.get("text")=="Catalog credits" or n.get("content-desc")=="Catalog credits" for n in root.iter("node"))
    return root


def workout_filter(root,current,title,option,cleared):
    """Select an exact choice inside the actual native filter list.

    Reopening a selected single-choice list scrolls to its checked entry.
    Clearing it must search upward for the first option, not keep scrolling
    farther down from a late-alphabet equipment choice.
    """
    root=choose(root,current)
    require(root,title)
    for attempt in range(10):
        lists=[n for n in root.iter("node") if n.get("class")=="android.widget.ListView"]
        assert len(lists)==1,"Expected filter's native choice list: "+title
        picker=lists[0]
        matches=[]
        for n in picker.iter("node"):
            if n.get("text")!=option or n.get("enabled")=="false":continue
            bounds=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",n.get("bounds") or "")
            if not bounds:continue
            a,b,c,d=map(int,bounds.groups())
            if c-a>30 and d-b>30:matches.append(n)
        if matches:
            assert len(matches)==1,"Duplicate filter option: "+option
            tap_node(matches[0])
            root=wait_ui()
            exact_control(root,cleared if option=="All" else option,require_clickable=True)
            return root
        if attempt==9:break
        assert picker.get("scrollable")=="true","Filter choice not present: "+option
        x1,y1,x2,y2=map(int,re.findall(r"\d+",picker.get("bounds")))
        assert x2>x1 and y2-y1>100,"Filter list has invalid bounds"
        x=(x1+x2)//2
        low=y1+int((y2-y1)*.2);high=y1+int((y2-y1)*.8)
        start,end=(low,high) if option=="All" else (high,low)
        shell(f"input swipe {x} {start} {x} {end} 350")
        root=wait_ui()
    raise AssertionError("Filter choice not reachable: "+title+" / "+option)


def workout_value(root,label,value):
    """Edit fields that can initially be below a dialog's visible viewport."""
    for _ in range(5):
        candidates=[n for n in root.iter("node") if n.get("class")=="android.widget.EditText" and
                    label in (n.get("content-desc"),n.get("text"),n.get("hint"))]
        if candidates:
            match=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",candidates[0].get("bounds") or "")
            if match:
                x1,y1,x2,y2=map(int,match.groups())
                if x2-x1>30 and y2-y1>30:return replace_field(root,label,value)
        # Scroll within the actual dialog viewport if needed, never tap a
        # clipped field or inadvertently drag the background workout screen.
        scroll=next((n for n in root.iter("node") if n.get("class")=="android.widget.ScrollView" and
                     n.get("scrollable")=="true"),None)
        assert scroll is not None,"Workout field not reachable: "+label
        x1,y1,x2,y2=map(int,re.findall(r"\d+",scroll.get("bounds")))
        x=(x1+x2)//2;h=y2-y1
        shell(f"input swipe {x} {y1+int(h*.8)} {x} {y1+int(h*.2)} 300")
        root=wait_ui()
    raise AssertionError("Workout field not reachable: "+label)


def workout_add_move(root,name):
    root=choose(root,"+ Add exercise")
    root=workout_search(root,name)
    return choose(root,"Add exercise: "+name)


def workout_create_routine(root,name,rower=False,customize=False,additional=False):
    root=choose(root,"+ Create routine" if additional else "Create routine")
    root=workout_value(root,"Routine name",name)
    root=close_input()
    root=workout_add_move(root,"Barbell Bench Press")
    exact_control(root,"3 sets · 0 kg · 10 reps")
    assert_no_preset_rest(root)
    if customize:
        root=choose(root,"Edit")
        root=workout_value(root,"Sets","2")
        root=workout_value(root,"Weight (kg)","40")
        root=workout_value(root,"Reps","8")
        root=close_input()
        assert_no_preset_rest(root)
        root=native_button(root,"Save exercise")
        exact_control(root,"2 sets · 40 kg · 8 reps")
        assert_no_preset_rest(root)
    if rower:
        root=workout_add_move(root,"Rowing Machine")
        root=scroll_until(root,"Rowing Machine")
        assert_no_preset_rest(root)
    return root


def workout_elapsed(root):
    """Read the actual current exercise timer via its dynamic accessible value."""
    root=scroll_until(root,"Exercise elapsed:",up=True)
    matches=[n for n in root.iter("node") if re.fullmatch(r"Exercise elapsed: \d+:[0-5]\d",n.get("content-desc") or "") and visible_match(n,"Exercise elapsed:") is not None]
    assert len(matches)==1,"Expected one current-exercise elapsed timer"
    minutes,seconds=map(int,re.findall(r"\d+",matches[0].get("content-desc")))
    return root,minutes*60+seconds


def advancing_workout_elapsed(root,previous,delay=1.3):
    time.sleep(delay)
    root,value=workout_elapsed(wait_ui())
    assert value>previous,"Current exercise elapsed time stopped or reset"
    return root,value


def workout_rest(root,paused=False):
    """Read current rest state, including the disabled stopwatch when elapsed is paused."""
    root=scroll_until(root,"Rest stopwatch:",up=True)
    nodes=[n for n in root.iter("node") if re.fullmatch(r"Rest stopwatch: \d+:[0-5]\d · (?:running|stopped)",n.get("content-desc") or "") and visible_match(n,"Rest stopwatch:") is not None]
    assert len(nodes)==1,"Expected one accessible Rest stopwatch"
    n=nodes[0]
    assert (n.get("clickable")=="true" and n.get("enabled")!="false") != paused,"Rest control enabled state differs from elapsed timer state"
    if paused:assert n.get("enabled")=="false" and n.get("clickable")!="true","Paused rest remains tappable"
    minutes,seconds=map(int,re.findall(r"\d+",n.get("content-desc")))
    return root,minutes*60+seconds,n.get("content-desc").endswith("running"),n


def assert_workout_timer_row(root):
    """Elapsed and tappable Rest must be adjacent, not a lower separate panel."""
    root=scroll_until(root,"Exercise elapsed:",up=True)
    elapsed=next(n for n in root.iter("node") if re.fullmatch(r"Exercise elapsed: \d+:[0-5]\d",n.get("content-desc") or ""))
    root,seconds,running,rest=workout_rest(root)
    a=tuple(map(int,re.findall(r"\d+",elapsed.get("bounds"))));b=tuple(map(int,re.findall(r"\d+",rest.get("bounds"))))
    assert len(a)==4 and len(b)==4 and a[2]<=b[0] and max(a[1],b[1])<min(a[3],b[3]),"Exercise elapsed and Rest are not adjacent"
    assert abs(a[1]-b[1])<=2,"Exercise elapsed and Rest are not aligned"
    toggle=exact_control(root,"Pause exercise timer",require_clickable=True)
    c=tuple(map(int,re.findall(r"\d+",toggle.get("bounds"))));density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    assert a[0]<=c[0]<c[2]<=a[2] and a[1]<=c[1]<c[3]<=a[3] and c[2]-c[0]>=round(48*density)-2 and c[3]-c[1]>=round(48*density)-2,"Elapsed pause icon is not a compact accessible in-tile control"
    return root,seconds,running


def toggle_workout_rest(root,start):
    root,before,running,node=workout_rest(root)
    assert running!=start,"Unexpected rest stopwatch state before user tap"
    tap_node(node)
    root,after,running,_=workout_rest(wait_ui())
    assert running==start,"Rest stopwatch did not toggle after user tap"
    assert after>=before,"Rest stopwatch lost accumulated time"
    return root,after


def pause_exercise_timer(root):
    root,elapsed_before=workout_elapsed(root)
    root,rest_before,_,_=workout_rest(root)
    exact_control(root,"Pause exercise timer",require_clickable=True)
    root=choose(root,"Pause exercise timer")
    root,elapsed=workout_elapsed(root)
    root,rest,running,_=workout_rest(root,paused=True)
    exact_control(root,"Resume exercise timer",require_clickable=True)
    assert not running and elapsed>=elapsed_before and rest>=rest_before,"Pause reset timer or failed to stop rest"
    return root,elapsed,rest


def assert_exercise_frozen(root,elapsed,rest,delay=1.35):
    time.sleep(delay)
    root=wait_ui()
    root,e=workout_elapsed(root)
    root,r,running,_=workout_rest(root,paused=True)
    exact_control(root,"Resume exercise timer",require_clickable=True)
    assert e==elapsed and r==rest and not running,"Paused exercise or rest still advanced"
    return root


def resume_exercise_timer(root,elapsed,rest):
    exact_control(root,"Resume exercise timer",require_clickable=True)
    root=choose(root,"Resume exercise timer")
    exact_control(root,"Pause exercise timer",require_clickable=True)
    root,e=workout_elapsed(root);root,r,running,_=workout_rest(root)
    assert e>=elapsed and r==rest and not running,"Resume reset elapsed/rest or automatically restarted rest"
    root,e=advancing_workout_elapsed(root,e)
    return root,e


def assert_no_preset_rest(root):
    retired={"Rest seconds","REST TIMER","+15s","-15s","Pause","Resume","Skip rest"}
    for n in root.iter("node"):
        for val in (n.get("text") or "",n.get("content-desc") or ""):
            assert val not in retired and not re.search(r"\b\d+s rest\b",val),"Retired preset-rest UI: "+val


def assert_active_actions(root):
    """Discard + Finish occupy equal, visible, pinned footer targets."""
    buttons=[exact_control(root,label,require_clickable=True) for label in ("Discard workout","Finish workout")]
    bounds=[tuple(map(int,re.findall(r"\d+",n.get("bounds")))) for n in buttons]
    a,b=bounds; density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    assert all(c[2]-c[0]>=round(48*density)-1 and c[3]-c[1]>=round(48*density)-1 for c in bounds),bounds
    assert abs(a[1]-b[1])<=2 and abs(a[3]-b[3])<=2 and a[2]<=b[0],"Discard/Finish not side by side"
    assert abs((a[2]-a[0])-(b[2]-b[0]))<=2,"Discard/Finish have unequal widths"
    return bounds


def assert_no_lower_rest_panel(root,position=0,total=2,evidence=None):
    """Scroll the active body, confirming obsolete rest controls are gone and
    the two new bottom footer targets stay pinned to the same bounds."""
    root=scroll_until(root,"Exercise elapsed:",up=True)
    pinned=assert_active_actions(root)
    previous=None;seen=set()
    for _ in range(10):
        assert_no_preset_rest(root)
        assert not any(n.get("text") in ("Play animation","Pause animation","Catalog credits") for n in root.iter("node"))
        assert assert_active_actions(root)==pinned,"Workout footer moved when content scrolled"
        seen.update(n.get("content-desc") or n.get("text") for n in root.iter("node"))
        # Timer captions are dynamic; their values must not affect detection
        # of the last scrollable viewport.
        signature=tuple((n.get("text"),n.get("content-desc"),n.get("bounds")) for n in root.iter("node") if
                        not (n.get("content-desc") or "").startswith(("Exercise elapsed:","Rest stopwatch:")) and
                        not re.fullmatch(r"\d+:[0-5]\d",n.get("text") or ""))
        if signature==previous:
            allowed=(("Previous exercise",) if position>0 else ())+(("Next exercise",) if position+1<total else ())
            actual={v for v in seen if v in ("Previous exercise","Next exercise")}
            assert actual==set(allowed),"Wrong first/middle/last/single navigation actions: "+str(actual)
            nav=[]
            for label in allowed:
                n=exact_control(root,label,require_clickable=True)
                nav.append(tuple(map(int,re.findall(r"\d+",n.get("bounds")))))
            width=pinned[1][2]-pinned[0][0]
            if len(nav)==1:assert nav[0][2]-nav[0][0]>=width*.9,"Single exercise navigation button not full width"
            if len(nav)==2:
                a,b=nav;assert a[2]<=b[0] and abs(a[1]-b[1])<=2 and abs(a[3]-b[3])<=2 and abs((a[2]-a[0])-(b[2]-b[0]))<=2,"Middle navigation buttons not equal/side-by-side"
            if evidence:shot(evidence,root)
            return scroll_until(root,"Exercise elapsed:",up=True)
        previous=signature
        page_swipe(root);root=wait_ui()
    raise AssertionError("Active workout bottom could not be reached")


def workout_record_set(root,fields,number=1):
    root=scroll_until(root,"Exercise elapsed:",up=True)
    root=choose(root,"Log set "+str(number))
    require(root,"Actual values")
    for label,value in fields:root=workout_value(root,label,value)
    root=close_input()
    return native_button(root,"Save set")


def assert_delete_set_adjacent(root,index,logged=False):
    root=scroll_until(root,"Exercise elapsed:",up=True)
    action=("Edit set " if logged else "Log set ")+str(index)
    root=scroll_to_control(root,action)
    set_button=exact_control(root,action,require_clickable=True)
    delete=exact_control(root,"Delete set "+str(index),require_clickable=True)
    a,b=(tuple(map(int,re.findall(r"\d+",n.get("bounds")))) for n in (set_button,delete))
    assert a[2]<=b[0]+2 and max(a[1],b[1])<min(a[3],b[3]),"Delete-set icon not adjacent to Log/Edit set"
    return root


def workout_delete_set(root,index,logged,confirm=True):
    root=scroll_until(root,"Exercise elapsed:",up=True)
    root=choose(root,"Delete set "+str(index))
    require(root,"Delete set "+str(index)+"?")
    if logged:require(root,"recorded values")
    else:require(root,"planned set")
    return native_button(root,"Delete set" if confirm else "Cancel")


def assert_logged_workout_set(root,index,values):
    root=scroll_until(root,"Exercise elapsed:",up=True)
    button="Edit set "+str(index)
    root=scroll_to_control(root,button)
    node=exact_control(root,button,require_clickable=True)
    parents={child:parent for parent in root.iter() for child in parent}
    card=parents.get(node)
    while card is not None and not any(n.get("text")=="Set "+str(index) for n in card.iter("node")):
        card=parents.get(card)
    assert card is not None and any(n.get("text")==values for n in card.iter("node")),"Recorded values not retained in Set "+str(index)+": "+values
    return root


def review_duration_value(root):
    root=choose(root,"Finish workout")
    require(root,"Only logged sets are saved")
    require(root,"Suggested session duration excludes explicit timer pauses")
    fields=[n for n in root.iter("node") if n.get("class")=="android.widget.EditText" and n.get("content-desc")=="Workout duration (minutes)"]
    assert len(fields)==1,"Missing actual suggested duration input"
    value=float(fields[0].get("text") or "0")
    assert math.isfinite(value) and value>0,"Suggested duration missing or invalid"
    return root,value


def workout_finish(root,minutes):
    root=choose(root,"Finish workout")
    require(root,"Only logged sets are saved")
    root=workout_value(root,"Workout duration (minutes)",str(minutes))
    root=close_input()
    return native_button(root,"Save workout")


WORKOUT_QA_SECOND="QA Alternate Bench"


def assert_workout_ready(root,selected,names,exercise_count,set_count,estimate):
    """The selected routine must drive the actual top Ready-to-train card."""
    root=scroll_until(root,"READY TO TRAIN",up=True)
    ready=exact_control(root,"READY TO TRAIN")
    start=exact_control(root,"Start workout",require_clickable=True)
    top=int(re.findall(r"\d+",ready.get("bounds"))[1])
    bottom=int(re.findall(r"\d+",start.get("bounds"))[1])
    assert top<bottom
    # Bound the hero by actual ready heading and Start action. The UI tree may
    # flatten decorative card parents, so do not match names from cards lower
    # on the home screen.
    def rect(n):return tuple(map(int,re.findall(r"\d+",n.get("bounds",""))))
    hero_nodes=[n for n in root.iter("node") if len(rect(n))==4 and top<=rect(n)[1]<rect(n)[3]<=bottom]
    titles={n.get("text") for n in hero_nodes} & set(names)
    assert titles=={selected},"Ready-to-train card did not follow selected routine: "+str(titles)
    for metric,expected in (("Exercises",str(exercise_count)),("Sets",str(set_count)),("Est. active min",str(estimate))):
        m=exact_control(root,metric);mb=rect(m)
        assert top<=mb[1]<mb[3]<=bottom
        # Prominent number is directly above its caption within the same
        # visual column (avoid matching an equal number in another metric).
        candidates=[n for n in hero_nodes if n.get("text")==expected and rect(n)[3]<=mb[1] and min(rect(n)[2],mb[2])>max(rect(n)[0],mb[0])]
        assert len(candidates)==1,(metric,expected)
    return root


def assert_workout_calendar(root,recorded="45",source="Sample data"):
    """Calendar uses a compact week row, accurate descriptions, no retired legend."""
    root=scroll_until(root,"Workout calendar")
    exact_control(root,"History",require_clickable=True)
    assert not any((n.get("text") or "").startswith("Checked: recorded") or
                   ("Recorded" in (n.get("text") or "") and "No data" in (n.get("text") or "") and "Recorded zero" in (n.get("text") or "")) for n in root.iter("node"))
    # Fixed demo dates are authoritative; inspect descriptions, not glyph colour.
    root=scroll_until(root,"Thu, 23 Jan 2025:")
    days=[n for n in root.iter("node") if re.fullmatch(r"(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), \d+ Jan 2025: .+",n.get("content-desc") or "")]
    assert len(days)==7,"Expected one compact accessible tile for each of seven dates"
    boxes=[tuple(map(int,re.findall(r"\d+",n.get("bounds")))) for n in days]
    assert all(len(b)==4 and b[2]-b[0]>30 and b[3]-b[1]>30 for b in boxes),boxes
    # Keep exact alignment: all tile outer bounds must share both edges,
    # and seven adjacent columns must be ordered without overlap.
    columns=sorted(boxes,key=lambda b:b[0])
    aligned=max(b[1] for b in boxes)-min(b[1] for b in boxes)<=2 and max(b[3] for b in boxes)-min(b[3] for b in boxes)<=2
    distinct_columns=all(left[2]<=right[0] for left,right in zip(columns,columns[1:]))
    if not aligned or not distinct_columns:
        # Capture actual hierarchy and pixels even when the first assertion
        # fails, so a layout defect can be diagnosed from both themes.
        stem="workout-calendar-alignment-failure"
        with open(OUT/(stem+".png"),"wb") as f:adb("exec-out","screencap","-p",stdout=f)
        ET.ElementTree(root).write(OUT/(stem+".xml"),encoding="utf-8",xml_declaration=True)
    assert aligned and distinct_columns,"Week tiles not aligned in one row: "+str([(n.get("content-desc"),b) for n,b in zip(days,boxes)])
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    assert max(b[3]-b[1] for b in boxes)<=round(56*density)+2,"Calendar tiles not compact"
    # Actual visible union of the header and week row must be compact, even
    # when non-accessible decorative card parents are flattened in the tree.
    heading=exact_control(root,"Workout calendar")
    history=exact_control(root,"History",require_clickable=True)
    all_bounds=boxes+[tuple(map(int,re.findall(r"\d+",n.get("bounds")))) for n in (heading,history)]
    assert max(b[3] for b in all_bounds)-min(b[1] for b in all_bounds)<=round(135*density)+2,"Calendar card not compact"
    require(root,"Thu, 23 Jan 2025: "+recorded+" min · "+source)
    require(root,"Wed, 22 Jan 2025: 30 min · Sample data")
    require(root,"Sun, 19 Jan 2025: No record")
    return root


def assert_workout_home_cards(root,selected,names,removed=()):
    """Scan all routine cards, asserting actual accessibility radio state.

    Looking only at the first viewport could miss a retired action on a card
    below the fold. Scroll through the Exercise library footer to the bottom.
    """
    root=scroll_until(root,"READY TO TRAIN",up=True)
    retired={"edit","select routine","selected routine","delete routine","recorded activity · daily / monthly","view history"}
    seen=set();seen_nodes=set();previous=None
    for _ in range(10):
        signature=tuple((n.get("text"),n.get("content-desc"),n.get("bounds")) for n in root.iter("node"))
        snapshot=set()
        for n in root.iter("node"):
            label=n.get("content-desc") or "";t=n.get("text") or ""
            assert label.casefold() not in retired and t.casefold() not in retired,"Retired Workout home action: "+(label or t)
            assert not any(label in ("Edit routine: "+name,"Select routine: "+name,"Selected routine: "+name) for name in removed),"Deleted routine still visible"
            if label.startswith(("Edit routine: ","Select routine: ","Selected routine: ")):
                assert n.get("clickable")=="true",label
                bounds=tuple(map(int,re.findall(r"\d+",n.get("bounds",""))))
                if len(bounds)!=4 or bounds[2]-bounds[0]<30 or bounds[3]-bounds[1]<30:continue
                if label.startswith(("Select routine: ","Selected routine: ")):
                    picked=label.startswith("Selected routine: ")
                    assert n.get("class")=="android.widget.RadioButton" and n.get("checkable")=="true",label
                    assert n.get("checked")==str(picked).lower() and n.get("selected")==str(picked).lower(),label
                assert label not in snapshot,"Duplicate routine action: "+label
                snapshot.add(label);seen.add(label)
            if label=="Exercise library" or t=="Exercise library":seen_nodes.add("Exercise library")
        if signature==previous:break
        previous=signature
        page_swipe(root);root=wait_ui()
    else:raise AssertionError("Workout home bottom not reached")
    expected={"Edit routine: "+name for name in names}
    expected|={("Selected routine: " if name==selected else "Select routine: ")+name for name in names}
    assert seen==expected, (seen,expected)
    assert "Exercise library" in seen_nodes,"Workout home footer not reached"
    return scroll_until(root,"READY TO TRAIN",up=True)


def workout_delete_routine(root,name,remaining):
    root=choose(root,"Edit routine: "+name)
    require(root,"Routine builder")
    root=scroll_to_control(root,"Delete routine")
    root=choose(root,"Delete routine");require(root,"Delete routine?")
    root=native_button(root,"Cancel")
    require(root,"Routine builder")
    require(root,"Delete routine")
    root=choose(root,"Delete routine");require(root,"Delete routine?")
    root=native_button(root,"Delete")
    root=assert_workout_ready(root,remaining,(remaining,),1,3,2)
    return assert_workout_home_cards(root,remaining,(remaining,),removed=(name,))


def workout_history_date_label(date):
    return f"{date.strftime('%a')}, {date.day} {date.strftime('%b %Y')}"


def assert_workout_history_page(root,date):
    require(root,"Workout history")
    label="Select workout history date: "+workout_history_date_label(date)
    root=scroll_to_control(root,label,up=True)
    selectors=[n for n in root.iter("node") if (n.get("content-desc") or "").startswith("Select workout history date:") and n.get("clickable")=="true"]
    assert len(selectors)==1 and selectors[0].get("content-desc")==label,"Expected one history date selector"
    retired={"7 days","7 days ✓","30 days","30 days ✓","Workout progress","Exercise progress","Planned sessions","All recorded activity · Daily / Monthly"}
    assert not any((n.get("text") or "") in retired or (n.get("content-desc") or "") in retired for n in root.iter("node")),"Old workout history range/summary/shortcut remains"
    return root


def workout_history_date(root,current,target):
    """Select a specific day in the native picker, then verify the new visible date."""
    root=assert_workout_history_page(root,current)
    label="Select workout history date: "+workout_history_date_label(current)
    root=choose(root,label)
    assert any("DatePicker" in (n.get("class") or "") or "CalendarView" in (n.get("class") or "") or "date_picker" in (n.get("resource-id") or "") for n in root.iter("node")),"Native workout date selector did not open"
    assert current.month==target.month and current.year==target.year,"Test fixture uses adjacent same-month dates"
    month=target.strftime("%B").casefold()
    day=str(target.day);year=str(target.year)
    matches=[]
    for n in root.iter("node"):
        desc=(n.get("content-desc") or "").casefold()
        if n.get("clickable")!="true" or n.get("enabled")=="false":continue
        if not (month in desc and re.search(r"\b"+day+r"\b",desc) and re.search(r"\b"+year+r"\b",desc)):continue
        rect=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",n.get("bounds") or "")
        if not rect:continue
        a,b,c,d=map(int,rect.groups())
        if c-a>30 and d-b>30:matches.append(n)
    assert len(matches)==1,"Expected unique target date in native calendar: "+target.isoformat()+"; "+str([(n.get("text"),n.get("content-desc"),n.get("class")) for n in root.iter("node") if n.get("clickable")=="true"])
    tap_node(matches[0]);root=wait_ui()
    root=native_button(root,"OK")
    return assert_workout_history_page(root,target)


def workout_session(root,name,date=datetime.date(2025,1,23),duration=None,logged_sets=None):
    root=choose(root,"History")
    root=assert_workout_history_page(root,date)
    label=f"View session: {name} · {workout_history_date_label(date)}"
    root=scroll_to_control(root,label)
    if duration is not None:
        require(root,duration);require(root,"Duration")
        assert any(n.get("text")==duration for n in root.iter("node")),"History duration is not a real clock-format value"
    if logged_sets is not None:require(root,str(logged_sets)+" logged sets")
    matches=[n for n in root.iter("node") if n.get("content-desc")==label and n.get("clickable")=="true"]
    assert len(matches)==1,"Expected one saved planner session, not duplicate records: "+label
    return choose(root,label)


def workout_library(root,theme):
    """Independent signed offline library/filter/animation shard."""
    root=open_workout_planner(root)
    require(root,"Build your first routine")
    root=assert_workout_calendar(root)
    root=scroll_until(root,"READY TO TRAIN",up=True)
    shot("workout-planner-home-"+theme,root)
    try:
        airplane_mode(True)
        root=choose(root,"Exercise library")
        require(root,"1,157 exercises")
        shot("workout-planner-library-"+theme,root)
        # Search plus equipment and muscle controls must filter real catalog.
        root=workout_search(root,"Barbell Bench Press")
        root=workout_filter(root,"All equipment","Filter by equipment","Smith machine","All equipment")
        require(root,"No matching exercises")
        root=workout_filter(root,"Smith machine","Filter by equipment","All","All equipment")
        require(root,"Exercise details: Barbell Bench Press")
        root=workout_filter(root,"All muscles","Filter by muscle","Chest","All muscles")
        require(root,"Exercise details: Barbell Bench Press")
        root=workout_filter(root,"Chest","Filter by muscle","All","All muscles")
        require(root,"Exercise details: Barbell Bench Press")
        for name,exercise_id,gear in WORKOUT_DEMOS:
            root=workout_search(root,name)
            root=choose(root,"Exercise details: "+name)
            root=assert_animation(root,exercise_id,pause_resume=exercise_id=="barbell-bench-press",verify_license=exercise_id=="barbell-bench-press")
            if exercise_id=="barbell-bench-press":
                root=assert_fullscreen_zoom(root,exercise_id,theme,"library",from_below=True)
            # The selected image is the guide for this particular named asset;
            # instructions and relevant actual equipment metadata coexist.
            require(root,name)
            root=scroll_until(root,"Equipment ·")
            required=require(root,"Equipment ·")
            assert gear.casefold() in ((required.get("text") or "")+" "+(required.get("content-desc") or "")).casefold(),(name,gear)
            root=scroll_until(root,"Exercise animation · "+exercise_id,up=True)
            shot("workout-guide-"+exercise_id+"-"+theme,root)
            root=choose(root,"Back")
        return choose(root,"Back")
    finally:
        airplane_mode(False)


def workout_seed_routines(root,theme,evidence=False):
    """Create both actual routines through the normal UI, never inject storage."""
    root=workout_create_routine(root,WORKOUT_QA_PLAN,rower=True,customize=True)
    if evidence:shot("workout-planner-builder-"+theme,root)
    root=choose(root,"Save routine");require(root,WORKOUT_QA_PLAN)
    root=assert_workout_ready(root,WORKOUT_QA_PLAN,(WORKOUT_QA_PLAN,),2,5,5)
    root=workout_create_routine(root,WORKOUT_QA_SECOND,additional=True)
    assert not any((n.get("text") or n.get("content-desc"))=="Delete routine" for n in root.iter("node"))
    root=choose(root,"Save routine")
    names=(WORKOUT_QA_PLAN,WORKOUT_QA_SECOND)
    root=assert_workout_ready(root,WORKOUT_QA_SECOND,names,1,3,2)
    root=assert_workout_home_cards(root,WORKOUT_QA_SECOND,names)
    if evidence:
        shot("workout-planner-selected-routine-"+theme,root)
        # Single-movement routine hides both navigation controls entirely.
        root=choose(root,"Start workout")
        root=assert_no_lower_rest_panel(root,position=0,total=1,evidence="workout-nav-single-"+theme)
        root=choose(root,"Discard workout");root=native_button(root,"Discard")
        # Independent temporary three-movement routine exercises the middle
        # pair of equal controls as well as actual first/last transitions.
        temp_name="QA Navigation three moves"
        root=workout_create_routine(root,temp_name,rower=True,additional=True)
        root=workout_add_move(root,"Leg Press")
        root=choose(root,"Save routine");root=choose(root,"Start workout")
        root=assert_no_lower_rest_panel(root,position=0,total=3,evidence="workout-nav-first-"+theme)
        root=choose(root,"Next exercise");require(root,"Rowing Machine")
        root=assert_no_lower_rest_panel(root,position=1,total=3,evidence="workout-nav-middle-"+theme)
        root=choose(root,"Next exercise");require(root,"Leg Press")
        root=assert_no_lower_rest_panel(root,position=2,total=3,evidence="workout-nav-last-"+theme)
        root=choose(root,"Previous exercise");require(root,"Rowing Machine")
        root=choose(root,"Discard workout");root=native_button(root,"Discard")
        root=choose(root,"Edit routine: "+temp_name)
        root=scroll_to_control(root,"Delete routine");root=choose(root,"Delete routine")
        root=native_button(root,"Delete")
    root=scroll_to_control(root,"Edit routine: "+WORKOUT_QA_PLAN)
    if not any(n.get("content-desc")=="Selected routine: "+WORKOUT_QA_PLAN for n in root.iter("node")):
        root=choose(root,"Select routine: "+WORKOUT_QA_PLAN)
    root=assert_workout_ready(root,WORKOUT_QA_PLAN,names,2,5,5)
    root=assert_workout_home_cards(root,WORKOUT_QA_PLAN,names)
    return root


def workout_session_flow(root,theme):
    """Independent offline routine, set, timer, zoom and calendar/history shard."""
    root=open_workout_planner(root)
    require(root,"Build your first routine")
    try:
        airplane_mode(True)
        root=workout_seed_routines(root,theme,evidence=True)
        root=choose(root,"Start workout")
        root=scroll_until(root,"Completed sets: 0 of 5",up=True,attempts=12);require(root,"Completed sets: 0 of 5")
        assert visible_match(root,"Up next · Rowing Machine") is not None,"Upcoming exercise must be near the top"
        next_label=exact_control(root,"Up next · Rowing Machine")
        guide=visible_match(root,"Exercise animation · barbell-bench-press")
        if guide is not None:
            assert int(re.findall(r"\d+",next_label.get("bounds"))[1])<int(re.findall(r"\d+",guide.get("bounds"))[1]),"Upcoming exercise below the guide"
        assert_active_actions(root)
        root,rest_initial,running=assert_workout_timer_row(root)
        assert rest_initial==0 and not running,"Rest should be idle before the user starts it"
        # The active routine reuses the same enlarged, accessible guide.
        root=assert_animation(root,"barbell-bench-press",pause_resume=True)
        root,bench_start=workout_elapsed(root)
        root,bench_before_set=advancing_workout_elapsed(root,bench_start)
        # Modify only this draft's set list. Added/unlogged removal changes the
        # denominator, and the last remaining set is protected.
        root=assert_delete_set_adjacent(root,1)
        root=choose(root,"+ Add set");root=scroll_until(root,"Completed sets: 0 of 6",up=True,attempts=12);require(root,"Completed sets: 0 of 6")
        root=workout_delete_set(root,3,logged=False);root=scroll_until(root,"Completed sets: 0 of 5",up=True,attempts=12);require(root,"Completed sets: 0 of 5")
        root=workout_delete_set(root,2,logged=False);root=scroll_until(root,"Completed sets: 0 of 4",up=True,attempts=12);require(root,"Completed sets: 0 of 4")
        root=scroll_to_control(root,"Log set 1")
        last=[n for n in root.iter("node") if n.get("content-desc")=="Delete set 1"]
        assert not any(n.get("enabled")!="false" and n.get("clickable")=="true" for n in last),"Last remaining set can be deleted"
        root=choose(root,"+ Add set");root=scroll_until(root,"Completed sets: 0 of 5",up=True,attempts=12);require(root,"Completed sets: 0 of 5")
        root,bench_after_set_edits=workout_elapsed(root)
        assert bench_after_set_edits>=bench_before_set,"Adding/deleting unlogged sets reset the exercise timer"
        bench_before_set=bench_after_set_edits
        root=workout_record_set(root,[("Weight (kg)","45"),("Reps","10")])
        root=scroll_until(root,"Completed sets: 1 of 5",up=True,attempts=12);require(root,"Completed sets: 1 of 5")
        root,bench_after_set=workout_elapsed(root)
        assert bench_after_set>=bench_before_set,"Logging a set reset its exercise elapsed time"
        root=scroll_until(root,"45 kg · 10 reps")
        shot("workout-planner-active-"+theme,root)
        root=assert_no_lower_rest_panel(root)
        # Logging no longer starts a preset countdown. Rest is an independently
        # user-toggled stopwatch, while elapsed always advances for this move.
        root,rest_zero,running,_=workout_rest(root)
        assert rest_zero==0 and not running,"Logging a set unexpectedly started rest"
        root,bench_rest_start=toggle_workout_rest(root,start=True)
        root,bench_at_rest_start=workout_elapsed(root)
        root,bench_while_rest=advancing_workout_elapsed(root,bench_at_rest_start)
        root,bench_rest_running,running,_=workout_rest(root)
        assert running and bench_rest_running>bench_rest_start,"Rest stopwatch did not advance while running"
        # Pausing an actual active move freezes both clocks and makes rest unavailable.
        root,paused_elapsed,paused_rest=pause_exercise_timer(root)
        root=assert_exercise_frozen(root,paused_elapsed,paused_rest)
        shot("workout-planner-paused-timers-"+theme,root)
        root,_=resume_exercise_timer(root,paused_elapsed,paused_rest)
        root,_=toggle_workout_rest(root,start=True)
        # A user inspecting and zooming the guide mid-session must not lose
        # logged work or pause either active stopwatch.
        root,elapsed_before_zoom=workout_elapsed(root)
        root,rest_before_zoom,running,_=workout_rest(root)
        assert running
        root=assert_fullscreen_zoom(root,"barbell-bench-press",theme,"active")
        root,elapsed_after_zoom=workout_elapsed(root)
        root,rest_after_zoom,running,_=workout_rest(root)
        assert running and rest_after_zoom>rest_before_zoom and elapsed_after_zoom>elapsed_before_zoom,"Full-screen guide interrupted the actual exercise/rest clocks"
        root=scroll_until(root,"Completed sets: 1 of 5",up=True,attempts=12);require(root,"Completed sets: 1 of 5")
        root=assert_logged_workout_set(root,1,"45 kg · 10 reps")
        root,bench_rest_stopped=toggle_workout_rest(root,start=False)
        root,bench_at_rest_stop=workout_elapsed(root)
        root,bench_after_rest_stop=advancing_workout_elapsed(root,bench_at_rest_stop)
        root,bench_rest_frozen,running,_=workout_rest(root)
        assert not running and bench_rest_frozen==bench_rest_stopped,"Stopped rest stopwatch kept advancing"
        assert bench_after_rest_stop>bench_at_rest_stop
        # Deliberately leave rest running when switching exercises; navigation
        # auto-stops and banks that exercise's rest independently of elapsed.
        root,_=toggle_workout_rest(root,start=True)
        root,bench_before_switch=workout_elapsed(root)
        assert bench_before_switch>=bench_after_rest_stop
        if bench_before_switch<10:
            root,bench_before_switch=advancing_workout_elapsed(root,bench_before_switch,delay=10-bench_before_switch+0.3)
        root,bench_rest_before_switch,running,_=workout_rest(root)
        assert running
        switch_started=time.monotonic()
        root=choose(root,"Next exercise")
        require(root,"Rowing Machine")
        root,rower_start=workout_elapsed(root)
        to_rower=time.monotonic()-switch_started
        assert rower_start<=math.ceil(to_rower)+2 and rower_start<bench_before_switch,"Next exercise inherited the previous elapsed timer"
        root,rower_rest_start,running,_=workout_rest(root)
        assert rower_rest_start==0 and not running,"Next exercise inherited the previous rest stopwatch"
        root=assert_no_lower_rest_panel(root,position=1,total=2)
        root=workout_record_set(root,[("Distance (km)","0.5"),("Duration (s)","90")])
        root=scroll_until(root,"Completed sets: 2 of 5",up=True,attempts=12);require(root,"Completed sets: 2 of 5")
        root,rower_after_set=workout_elapsed(root)
        assert rower_after_set>=rower_start,"Logging cardio reset its exercise elapsed timer"
        root,rower_rest_after_set,running,_=workout_rest(root)
        assert rower_rest_after_set==0 and not running,"Logging cardio unexpectedly started rest"
        root=scroll_until(root,"0.5 km · 90 s")
        root,_=toggle_workout_rest(root,start=True)
        # Returning to the first exercise resumes its banked time, excluding
        # wall-clock time spent on the rower. Transition latency is accounted
        # for explicitly, so slow ADB calls do not look like timer leakage.
        root,rower_before_previous=workout_elapsed(root)
        if rower_before_previous-rower_start<5:
            root,rower_before_previous=advancing_workout_elapsed(root,rower_before_previous,delay=5-(rower_before_previous-rower_start)+0.3)
        root,rower_rest_before_previous,running,_=workout_rest(root)
        assert running
        if rower_rest_before_previous==0:
            root,rower_before_previous=advancing_workout_elapsed(root,rower_before_previous)
            root,rower_rest_before_previous,running,_=workout_rest(root)
        assert running and rower_rest_before_previous>0
        switch_started=time.monotonic()
        root=choose(root,"Previous exercise")
        require(root,"Barbell Bench Press")
        root,bench_resumed=workout_elapsed(root)
        to_bench=time.monotonic()-switch_started
        assert bench_before_switch<=bench_resumed<=bench_before_switch+math.ceil(to_rower+to_bench)+4,"Exercise timer reset or counted time spent on another exercise"
        root,bench_rest_return,running,_=workout_rest(root)
        assert not running and bench_rest_before_switch<=bench_rest_return<=bench_rest_before_switch+math.ceil(to_rower)+3,"Switching did not auto-stop or correctly retain bench rest"
        shot("workout-planner-exercise-timer-"+theme,root)
        root=choose(root,"Next exercise")
        require(root,"Rowing Machine")
        root,rower_resumed=workout_elapsed(root)
        assert rower_resumed>=rower_before_previous,"Returning to the rower reset its timer"
        root,rower_rest_return,running,_=workout_rest(root)
        assert not running and rower_rest_return>=rower_rest_before_previous,"Switching did not retain rower rest as stopped"
        root=scroll_until(root,"0.5 km · 90 s")
        # The whole-session suggested duration is frozen during explicit active pause.
        root,rower_frozen,rower_rest_frozen=pause_exercise_timer(root)
        root,suggested=review_duration_value(root)
        root=native_button(root,"Cancel");root=assert_exercise_frozen(root,rower_frozen,rower_rest_frozen,delay=2.1)
        root,suggested_again=review_duration_value(root)
        assert suggested_again==suggested,"Whole-session suggestion included explicit pause time"
        root=native_button(root,"Cancel");root,_=resume_exercise_timer(root,rower_frozen,rower_rest_frozen)
        root,resumed_suggestion=review_duration_value(root)
        assert resumed_suggestion>suggested,"Whole-session suggestion failed to resume after pause"
        root=native_button(root,"Cancel")
        # Only two sets of the five planned are saved; unlogged sets are not
        # fabricated into history or in the ordinary daily duration record.
        root=workout_finish(root,"12.5")
        require(root,"COMPLETED WORKOUT");require(root,"12:30");require(root,"Duration")
        root=scroll_until(root,"Set 1 · 45 kg · 10 reps")
        require(root,"Set 1 · 45 kg · 10 reps")
        root=scroll_until(root,"Set 1 · 0.5 km · 90 s")
        require(root,"Set 1 · 0.5 km · 90 s")
        assert not any((n.get("content-desc") or "").startswith("Set 2 ·") or (n.get("text") or "")=="Set 2" for n in root.iter("node"))
        shot("workout-planner-session-"+theme,root)
        root=choose(root,"Done")
        root=assert_workout_calendar(root,recorded="57.5",source="Local sessions")
        today=datetime.date(2025,1,23);missing=datetime.date(2025,1,19);sample=datetime.date(2025,1,22)
        root=workout_session(root,WORKOUT_QA_PLAN,date=today,duration="12:30",logged_sets=2)
        require(root,"COMPLETED WORKOUT")
        root=choose(root,"Back")
        root=assert_workout_history_page(root,today)
        root=scroll_until(root,"Set 1 · 45 kg · 10 reps")
        require(root,"Set 1 · 45 kg · 10 reps")
        root=scroll_until(root,"Set 1 · 0.5 km · 90 s")
        require(root,"Set 1 · 0.5 km · 90 s")
        # A date with no records must not display today's planner sets.
        root=workout_history_date(root,today,missing)
        require(root,"No workouts recorded on this date.")
        assert not any(WORKOUT_QA_PLAN in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) or "45 kg · 10 reps" in (n.get("text") or "") for n in root.iter("node"))
        shot("workout-planner-history-empty-date-"+theme,root)
        # A different recorded day presents its own actual shared sample total,
        # not fabricated exercise names / planner sets from today's session.
        root=workout_history_date(root,missing,sample)
        require(root,"Sample workout activity");require(root,"30:00");require(root,"Synced daily duration")
        assert not any(WORKOUT_QA_PLAN in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
        root=workout_history_date(root,sample,today)
        root=scroll_until(root,"Set 1 · 45 kg · 10 reps")
        require(root,"Set 1 · 45 kg · 10 reps")
        root=scroll_until(root,"Set 1 · 0.5 km · 90 s")
        require(root,"Set 1 · 0.5 km · 90 s")
        shot("workout-planner-history-"+theme,root)
        root=choose(root,"Back")
        # Workout Stats continues to use the existing local log store.
        root=choose(root,"Back")
        root=choose(root,"Home")
        root=choose(choose(root,"Quick add"),"Workout Stats")
        root=scroll_until(root,WORKOUT_QA_PLAN+", 12.50 min")
        assert sum((n.get("content-desc") or "").startswith(WORKOUT_QA_PLAN+", 12.50 min,") for n in root.iter("node"))==1
        root=choose(root,WORKOUT_QA_PLAN+", 12.50 min")
        require(root,"COMPLETED WORKOUT")
        root=choose(root,"Done")
        return root
    finally:
        airplane_mode(False)


def workout_persistence_flow(root,theme,reuse_fixture=False):
    """Independent durable draft/history and safe deletion shard."""
    root=open_workout_planner(root)
    try:
        airplane_mode(True)
        if not reuse_fixture:
            require(root,"Build your first routine")
            root=workout_seed_routines(root,theme)
            root=choose(root,"Start workout")
            root=workout_record_set(root,[("Weight (kg)","45"),("Reps","10")])
            root=scroll_until(root,"Completed sets: 1 of 5",up=True,attempts=12);require(root,"Completed sets: 1 of 5")
            root=choose(root,"Next exercise")
            root=workout_record_set(root,[("Distance (km)","0.5"),("Duration (s)","90")])
            root=scroll_until(root,"Completed sets: 2 of 5",up=True,attempts=12);require(root,"Completed sets: 2 of 5")
            root=workout_finish(root,"12.5")
            require(root,"COMPLETED WORKOUT")
            root=scroll_until(root,"Set 1 · 45 kg · 10 reps")
            root=scroll_until(root,"Set 1 · 0.5 km · 90 s")
            root=choose(root,"Done")
        # Restart after saving: no process-local fake can satisfy this.
        shell("am force-stop "+PACKAGE)
        root=open_workout_planner(start())
        require(root,WORKOUT_QA_PLAN)
        root=choose(root,"Start workout")
        root=scroll_until(root,"Previous: 45 kg · 10 reps")
        require(root,"Previous: 45 kg · 10 reps")
        shot("workout-planner-previous-"+theme,root)
        root=workout_record_set(root,[("Weight (kg)","47.5"),("Reps","8")])
        root=scroll_until(root,"Completed sets: 1 of 5",up=True,attempts=12);require(root,"Completed sets: 1 of 5")
        root=choose(root,"+ Add set");root=scroll_until(root,"Completed sets: 1 of 6",up=True,attempts=12);require(root,"Completed sets: 1 of 6")
        root=workout_record_set(root,[("Weight (kg)","50"),("Reps","6")],number=2)
        root=scroll_until(root,"Completed sets: 2 of 6",up=True,attempts=12);require(root,"Completed sets: 2 of 6")
        root=assert_delete_set_adjacent(root,1,logged=True)
        # Cancelling a destructive recorded-set dialog preserves both entries.
        root=workout_delete_set(root,1,logged=True,confirm=False)
        root=scroll_until(root,"Completed sets: 2 of 6",up=True,attempts=12);require(root,"Completed sets: 2 of 6")
        root=assert_logged_workout_set(root,1,"47.5 kg · 8 reps")
        root=assert_logged_workout_set(root,2,"50 kg · 6 reps")
        root=workout_delete_set(root,1,logged=True)
        root=scroll_until(root,"Completed sets: 1 of 5",up=True,attempts=12);require(root,"Completed sets: 1 of 5")
        # The old Set 2 is now the actual Set 1; the removed recorded entry
        # cannot leak into the subsequent completed history.
        root=assert_logged_workout_set(root,1,"50 kg · 6 reps")
        assert not any((n.get("text") or "")=="47.5 kg · 8 reps" for n in root.iter("node"))
        root=scroll_to_control(root,"Log set 2")
        shot("workout-planner-reindexed-sets-"+theme,root)
        root,bench_before_restart=workout_elapsed(root)
        root,_=toggle_workout_rest(root,start=True)
        root,bench_before_restart=advancing_workout_elapsed(root,bench_before_restart)
        root,bench_before_restart,bench_rest_before_restart=pause_exercise_timer(root)
        root=assert_exercise_frozen(root,bench_before_restart,bench_rest_before_restart)
        root=choose(root,"Next exercise")
        require(root,"Rowing Machine")
        root,rower_before_restart=workout_elapsed(root)
        root,_=toggle_workout_rest(root,start=True)
        root,rower_before_restart=advancing_workout_elapsed(root,rower_before_restart)
        root,rower_rest_before_restart,running,_=workout_rest(root)
        assert running
        shell("am force-stop "+PACKAGE)
        root=open_workout_planner(start())
        require(root,"WORKOUT IN PROGRESS");require(root,"1 / 5 sets logged")
        root=choose(root,"Resume workout")
        require(root,"Rowing Machine")
        root,rower_after_restart=workout_elapsed(root)
        assert rower_after_restart>=rower_before_restart,"Process restart lost the active exercise timer"
        root,rower_rest_after_restart,running,_=workout_rest(root)
        assert running and rower_rest_after_restart>=rower_rest_before_restart,"Process restart lost the running rest stopwatch"
        root=choose(root,"Previous exercise")
        require(root,"Barbell Bench Press")
        root,bench_after_restart=workout_elapsed(root)
        assert bench_after_restart==bench_before_restart,"Process restart lost the explicitly paused banked exercise timer"
        root,bench_rest_after_restart,running,_=workout_rest(root,paused=True)
        assert not running and bench_rest_after_restart==bench_rest_before_restart,"Process restart lost the stopped rest stopwatch"
        root=assert_exercise_frozen(root,bench_before_restart,bench_rest_before_restart)
        shot("workout-planner-paused-after-restart-"+theme,root)
        root,_=resume_exercise_timer(root,bench_before_restart,bench_rest_before_restart)
        root=assert_logged_workout_set(root,1,"50 kg · 6 reps")
        require(root,"Previous: 45 kg · 10 reps")
        shot("workout-planner-resumed-"+theme,root)
        root=choose(root,"Discard workout");root=native_button(root,"Discard")
        root=workout_delete_routine(root,WORKOUT_QA_PLAN,WORKOUT_QA_SECOND)
        shot("workout-planner-after-routine-delete-"+theme,root)
        root=workout_session(root,WORKOUT_QA_PLAN,date=datetime.date(2025,1,23),duration="12:30",logged_sets=2)
        require(root,"COMPLETED WORKOUT")
        root=scroll_until(root,"Set 1 · 45 kg · 10 reps")
        assert not any("47.5 kg" in (n.get("text") or "") or "50 kg" in (n.get("text") or "") for n in root.iter("node"))
        root=choose(root,"Home")
        root=choose(choose(root,"Quick add"),"Workout Stats")
        root=scroll_until(root,WORKOUT_QA_PLAN+", 12.50 min")
        assert sum((n.get("content-desc") or "").startswith(WORKOUT_QA_PLAN+", 12.50 min,") for n in root.iter("node"))==1,"Deleting the routine changed the completed daily duration record"
        root=choose(root,WORKOUT_QA_PLAN+", 12.50 min")
        require(root,"COMPLETED WORKOUT")
        root=scroll_until(root,"Set 1 · 45 kg · 10 reps")
        root=choose(root,"Home")
        return root
    finally:
        airplane_mode(False)


def workout_isolation(root,theme):
    """Both demo-to-real and real-to-demo stores, through ordinary navigation."""
    root=choose(root,"Exit demo");require(root,"No score")
    root=open_workout_planner(root)
    require(root,"Build your first routine")
    assert not any(WORKOUT_QA_PLAN in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
    root=choose(root,"History")
    require(root,"No workouts recorded on this date.")
    shot("workout-planner-real-empty-"+theme,root)
    root=choose(root,"Back");root=choose(root,"Back")
    root=choose(root,"Home")
    root=choose(choose(root,"Quick add"),"Workout Stats")
    root=scroll_until(root,"No manual workout saved for this day")
    assert not any(WORKOUT_QA_PLAN in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
    if theme=="dark":
        # Save an independently named real synthetic session and demonstrate
        # that entering and leaving demo cannot overwrite or mix it.
        root=open_workout_planner(root)
        root=workout_create_routine(root,WORKOUT_QA_REAL)
        root=choose(root,"Save routine")
        root=choose(root,"Start workout")
        root=workout_record_set(root,[("Weight (kg)","55"),("Reps","7")])
        root=workout_finish(root,"9")
        require(root,"COMPLETED WORKOUT");require(root,"9:00");require(root,"Set 1 · 55 kg · 7 reps")
        shot("workout-planner-real-saved-dark",root)
        root=choose(root,"Home")
        root=enter_demo(root)
        root=open_workout_planner(root)
        # Demo.switch deliberately reseeds its preview namespace on each newly
        # entered demo; existing demo-local activity remains date-correct,
        # but the freshly generated real plan must not leak.
        require(root,"Build your first routine")
        assert not any(WORKOUT_QA_REAL in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
        root=choose(root,"History")
        root=assert_workout_history_page(root,datetime.date(2025,1,23))
        require(root,"Strength training");require(root,"45:00");require(root,"Local workout")
        assert not any(WORKOUT_QA_REAL in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
        shot("workout-planner-demo-isolated-dark",root)
        root=choose(root,"Exit demo")
        shell("am force-stop "+PACKAGE)
        root=open_workout_planner(start())
        require(root,WORKOUT_QA_REAL)
        root=choose(root,"History")
        require(root,WORKOUT_QA_REAL);require(root,"9:00");require(root,"1 logged sets")
        assert not any(WORKOUT_QA_PLAN in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
        shot("workout-planner-real-after-demo-dark",root)
    return root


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
            n=require(root,"Interactive body model. Rotate by dragging horizontally.")
            bounds=list(map(int,re.findall(r"\d+",n.get("bounds",""))))
            assert len(bounds)==4 and bounds[2]-bounds[0]>120 and bounds[3]-bounds[1]>120, "Invalid body model bounds"
            return root,bounds
        root=wait_ui()
    raise AssertionError("Offline body model did not finish loading")

BODY_AREAS=("Neck","Shoulders","Chest","Waist","Hip","Back","Upper arm","Forearm","Wrist","Hand","Thigh","Calf","Foot")
REFERENCE_DIMENSIONS={"Neck":"37.1","Shoulders":"111.3","Chest":"95.5","Waist":"81.7","Hip":"92.7","Back":"42.8","Upper arm":"31.7","Forearm":"28.8","Wrist":"17.1","Hand":"19.4","Thigh":"54.7","Calf":"35.8","Foot":"27.1"}
REFERENCE_ONLY_DIMENSIONS={"Shoulders":("Shoulder circumference","Reference estimate"),"Back":("Back width (interscye)","Reference width"),"Forearm":("Forearm circumference (flexed)","Reference estimate · flexed"),"Hand":("Hand length","Reference length"),"Foot":("Foot length","Reference length")}
TAPE_AREAS={"Neck","Chest","Waist","Hip","Upper arm","Wrist","Thigh","Calf"}

def select_body_area(root,area):
    root=scroll_until(root,"Body View",up=True,attempts=12)
    root=scroll_to_control(root,"Select areas")
    root=choose(root,"Select areas")
    root=choose(root,area)
    root=scroll_until(root,"Body View",up=True)
    return wait_body_model(root)[0]

def assert_body_callouts(root,selected=None,reference=False):
    nodes=[n for n in root.iter("node") if n.get("visible-to-user","true")!="false"]
    desc=[(n.get("content-desc") or "") for n in nodes]
    assert not any(x.startswith("Select ") and "hotspot" in x for x in desc),"Retired static hotspot remains"
    overview=[n for n in nodes if " reference label" in (n.get("content-desc") or "")]
    selected_nodes=[n for n in nodes if "selected measurement" in (n.get("content-desc") or "")]
    if reference and selected is None:
        assert len(overview)==13, "Reference full-body must expose all 13 approved callouts: "+str([n.get("content-desc") for n in overview])
        assert not selected_nodes,"Unselected reference overview contains selected card"
        names=set();boxes=[]
        for n in overview:
            label=n.get("content-desc");name=label.split(" reference label")[0];names.add(name)
            assert name in REFERENCE_DIMENSIONS and label==name+" reference label · "+REFERENCE_DIMENSIONS[name]+" cm",label
            box=tuple(map(int,re.findall(r"\d+",n.get("bounds",""))))
            assert len(box)==4 and box[2]>box[0] and box[3]>box[1],label
            for other,ob in boxes:
                assert min(box[2],ob[2])<=max(box[0],ob[0]) or min(box[3],ob[3])<=max(box[1],ob[1]),f"Overlapping Reference callouts: {name} and {other}"
            boxes.append((name,box))
        assert names==set(BODY_AREAS),names
        assert not any(n.get("content-desc","").startswith("Head reference label") for n in nodes), "Retired Head reference label remains"
        require(root,"Waist reference label · 81.7 cm")
    else:
        assert not overview,"Unselected reference labels leaked into current/previous or close-up"
        assert (len(selected_nodes)==1 if selected is not None else not selected_nodes),str(desc)
        if selected is not None:require(root,selected+" selected measurement")

def assert_close_body_focus(root):
    root=scroll_to_control(root,"Reset")
    zoom=next(n.get("text","") for n in root.iter("node") if n.get("content-desc")=="Reset")
    assert re.fullmatch(r"[0-9]+%",zoom) and int(zoom[:-1])>=300, "Selected area must zoom closely: "+zoom
    return scroll_until(root,"Body View",up=True)

def body_fixture_frame(root,region,orientation):
    """Get actual full viewport pixels and project known synthetic geometry.

    In Reference selection the app uses its 178cm source template (no
    measurement morph), exact auto-focus zoom, and the reported orientation.
    Sample inside the visible GL viewport away from the overlaid callout.
    """
    assert_body_callouts(root,region,reference=True)
    root=scroll_to_control(root,"Reset")
    zoom_label=next(n.get("text","") for n in root.iter("node") if n.get("content-desc")=="Reset")
    expected_zoom=300 if region in ("Chest","Back","Shoulders") else 330
    assert zoom_label==f"{expected_zoom}%","Unexpected actual selected-region zoom: "+zoom_label
    root=scroll_until(root,"Body View",up=True,attempts=12)
    root,bounds=wait_body_model(root)
    x1,y1,x2,y2=bounds
    density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
    screen_width=int(re.findall(r"(\d+)x\d+",read_shell("wm size"))[-1])
    model_height=max(y2-y1,round((540 if screen_width/density<350 else 585)*density))
    aspect=(x2-x1)/model_height
    scale=model_height/(2*max(.995,.40/aspect)/(expected_zoom/100))
    pixels=animation_pixels(bounds)
    width=x2-x1
    def point(dx,dy):
        return round(width/2+dx*scale*(1 if orientation=="Front" else -1)),round(model_height/2-dy*scale)
    callout=visible_match(root,region+" selected measurement")
    assert callout is not None,"Selected region callout not rendered"
    cx1,cy1,cx2,cy2=map(int,re.findall(r"\d+",callout.get("bounds")))
    def sample(dx,dy,radius=2):
        x,y=point(dx,dy)
        assert 3<=x<width-3 and 3<=y<y2-y1-3,"Synthetic color sample outside visible GL viewport"
        assert x1+x+radius<cx1 or x1+x-radius>cx2 or y1+y+radius<cy1 or y1+y-radius>cy2, "Sample overlaps selected callout"
        # Median 5x5 endpoint regions tolerate actual clay grain; the dense
        # seam probe below instead checks every single foreground pixel.
        offsets=[4*(yy*width+xx) for yy in range(y-radius,y+radius+1) for xx in range(x-radius,x+radius+1)]
        return tuple(sorted(pixels[j+c] for j in offsets)[len(offsets)//2] for c in range(3))
    def screen_point(dx,dy):
        x,y=point(dx,dy);return x1+x,y1+y
    return root,sample,screen_point,scale


def rgb_distance(a,b):
    return sum(abs(x-y) for x,y in zip(a,b))


def assert_body_fixture_panel(root,region,orientation):
    root,sample,screen_point,scale=body_fixture_frame(root,region,orientation)
    _,_,col,neighbor=body_fixture.panel_for(region)
    direction=1 if col==0 else -1
    # Shared boundary is midway between neighboring subgroup centers. The
    # positive vertical offset avoids the selected callout and its arrow.
    dy=.060
    neutral=sample(direction*.13,dy)
    neighbor2=sample(direction*.15,dy)
    assert min(neutral)>30 and max(neutral)-min(neutral)<=25, (region,orientation,"unselected region tinted",neutral)
    assert rgb_distance(neutral,neighbor2)<=16,(region,orientation,"unselected area changed",neutral,neighbor2)
    # Track every measured point across the true shared subgroup seam, which
    # has zero legacy authored alpha in the synthetic V3 mesh. A gray gap,
    # missing tint, or sharp subgroup break must fail.
    path=[sample(dx,dy) for dx in (-.055,-.040,-.025,-.015,-.010,-.005,0,.005,.010,.015,.025,.040,.055)]
    assert rgb_distance(path[0],path[-1])>=35,(region,orientation,"subgroups indistinguishable",path)
    assert min(rgb_distance(c,neutral) for c in path)>=30,(region,orientation,"artificial neutral interior stripe",neutral,path)
    dense=[sample(i/scale,dy,radius=0) for i in range(-round(.015*scale),round(.015*scale)+1)]
    assert min(rgb_distance(c,neutral) for c in dense)>=30,(region,orientation,"actual gray pixel inside contiguous subgroup seam",neutral,dense)
    assert max(rgb_distance(a,b) for a,b in zip(path,path[1:]))<=75,(region,orientation,"hard interior subgroup break",path)
    # At the true selected/unselected union perimeter the last 0.0105 model
    # units fade toward neutral. Interior seams above do not fade.
    edge=sample(direction*(body_fixture.PANEL_WIDTH/2-.004),dy)
    inner=sample(direction*(body_fixture.PANEL_WIDTH/2-.035),dy)
    assert rgb_distance(edge,neutral)<.75*rgb_distance(inner,neutral),(region,orientation,"selected edge failed soft fade",edge,inner,neutral)
    print("Synthetic selected region actual framebuffer",region,orientation,
          "neutral",neutral,"subgroup endpoints",path[0],path[-1],
          "smallest interior contrast",min(rgb_distance(c,neutral) for c in path),
          "edge/interior contrast",rgb_distance(edge,neutral),rgb_distance(inner,neutral),flush=True)
    shot("body-seam-"+region.lower().replace(" ","-")+"-"+orientation.lower()+"-dark",root)
    return root,screen_point(direction*.13,dy),neighbor


def assert_body_fixture_waist(root):
    root,sample,_,_=body_fixture_frame(root,"Waist","Front")
    # The specialized waist guide uses immutable source-space y=.05–.41,
    # centered at .23 on this abstract plane. No anatomy/person data exists.
    center=.23
    upper=sample(.04,.31-center);lower=sample(.04,.15-center);oblique=sample(.14,.27-center)
    neutral=sample(.16,.08-center)
    assert min(neutral)>30 and max(neutral)-min(neutral)<=25,("waist exterior bleed",neutral)
    assert upper[0]>upper[1]+10 and upper[0]>upper[2]+8,("upper rectus rose missing",upper)
    assert lower[2]>lower[0]+10 and lower[2]>lower[1]+8,("lower rectus blue missing",lower)
    assert oblique[0]>oblique[2]+15 and oblique[1]>oblique[2]+10,("oblique amber missing",oblique)
    groove=[sample(.04,y-center) for y in (.205,.21,.215,.22,.225,.23,.235,.24,.245)]
    assert min(rgb_distance(c,neutral) for c in groove)>=25,("waist interior gray gap",neutral,groove)
    shot("body-seam-waist-front-dark",root)
    return root


def validate_private_region_gradients(root):
    """Real Android shader/picking test using only synthetic private V3 geometry."""
    root=import_synthetic_body_model(root,continuous=True)
    root=scroll_until(root,"Reference form",up=True)
    root=choose(root,"Reference form")
    root,_=wait_body_model(root)
    root=scroll_to_control(root,"Front");root=choose(root,"Front")
    assert any(n.get("content-desc")=="Front" and n.get("selected")=="true" for n in root.iter("node"))
    root=select_body_area(root,"Chest")
    # Prove an actual tap on the adjacent neutral panel picks its own region;
    # this is not a second accessible-dialog selection.
    root,point,neighbor=assert_body_fixture_panel(root,"Chest","Front")
    assert neighbor==12,"Synthetic chest touches Shoulders"
    shell(f"input tap {point[0]} {point[1]}")
    root,_=wait_body_model(wait_ui())
    require(root,"Shoulders selected measurement")
    root,_,_=assert_body_fixture_panel(root,"Shoulders","Front")
    for region in ("Upper arm","Thigh","Calf"):
        root=select_body_area(root,region)
        root,_,_=assert_body_fixture_panel(root,region,"Front")
    root=select_body_area(root,"Waist")
    root=assert_body_fixture_waist(root)
    # Native orientation controls genuinely rotate the imported geometry.
    root=scroll_to_control(root,"Back");root=choose(root,"Back")
    assert any(n.get("content-desc")=="Back" and n.get("selected")=="true" for n in root.iter("node"))
    for region in ("Back","Shoulders","Upper arm","Thigh","Calf"):
        root=select_body_area(root,region)
        root,_,_=assert_body_fixture_panel(root,region,"Back")
    root=scroll_to_control(root,"Reset");root=choose(root,"Reset")
    root=scroll_until(root,"Body View",up=True);root,_=wait_body_model(root)
    assert_body_callouts(root,reference=True)
    print("Actual V3 private-model compatibility, selected adjacent seams, soft exterior, exact picking and front/rear colors passed.",flush=True)
    return root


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
SECTIONS=("measure","body","quick","habits","analytics","profile","sync","home","workout-library","workout-session","workout-persistence")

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
        # Uniform metric cards must be compared fully on-screen; clipping by
        # the ScrollView could otherwise make unequal cards look equal.
        metric_prefixes=("Weight, 89.6 kg","BMI, 27.8","BFR, 27.1 %")
        for _ in range(4):
            metric_bounds=[]
            for value in metric_prefixes:
                n=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith(value))
                metric_bounds.append(tuple(map(int,re.findall(r"\d+",n.get("bounds")))))
            scroll=next((n for n in root.iter("node") if n.get("class")=="android.widget.ScrollView" and n.get("scrollable")=="true"),None)
            assert scroll is not None,"Measure metric grid missing its ScrollView"
            sx1,sy1,sx2,sy2=map(int,re.findall(r"\d+",scroll.get("bounds")))
            if min(b[1] for b in metric_bounds)>sy1+2 and max(b[3] for b in metric_bounds)<sy2-2:break
            x=(sx1+sx2)//2;offset=min(220,(sy2-sy1)//3)
            if max(b[3] for b in metric_bounds)>=sy2-2:
                y=sy1+int((sy2-sy1)*.75);end=y-offset
            else:
                y=sy1+int((sy2-sy1)*.25);end=y+offset
            shell(f"input swipe {x} {y} {x} {end} 300");root=wait_ui()
        else:raise AssertionError("First Measure metric row could not be fully revealed")
        assert max(b[1] for b in metric_bounds)-min(b[1] for b in metric_bounds)<=2 and metric_bounds[0][2]<=metric_bounds[1][0] and metric_bounds[1][2]<=metric_bounds[2][0], "Measure metrics must use three aligned columns"
        assert max(b[3] for b in metric_bounds)-min(b[3] for b in metric_bounds)<=2, "Measure metric cards in the row have unequal heights"
        widths=[b[2]-b[0] for b in metric_bounds]
        assert min(widths)>30 and max(widths)-min(widths)<=2, "Measure metric cards have unequal widths"
        # Numeric values and units are laid out by a single styled text view.
        for value_text in ("89.6 kg","27.1 %"):
            assert any((n.get("text") or "")==value_text for n in root.iter("node")), "Measurement and unit must appear together: "+value_text
        bmi_node=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith("BMI, 27.8"))
        assert "BMI screening: Overweight" in bmi_node.get("content-desc",""), "Adult BMI category missing"
        for prefix in ("Weight, 89.6 kg","BFR, 27.1 %"):
            n=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith(prefix))
            assert "BMI screening:" not in n.get("content-desc",""), "Unsupported metric incorrectly assigned BMI status"
        row_control=next((n for n in root.iter("node") if n.get("content-desc")==labels[0]),None)
        if row_control is not None:
            assert metric_bounds[0][1]>=int(re.findall(r"\d+",row_control.get("bounds"))[3]), "Measure cards precede action row"
        require(root,"↓ 0.2")
        for title,prefix in zip(("Weight","BMI","BFR"),metric_prefixes):assert_metric_inline_icon(root,title,prefix)
        # BMI moving toward adult healthy range is green; neutral-direction
        # BFR reduction is displayed red, not an unsupported health claim.
        root=assert_measure_delta_color(root,"↓ 0.2","green")
        root=assert_measure_delta_color(root,"↓ 0.6 pp","red")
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
            assert not any((n.get("content-desc") or "").startswith("Information about ") or (n.get("text") or "")=="ⓘ" for n in root.iter("node")),"Retired separate info glyph/action remains"
        root=assert_measure_delta_color(root,"↑ 0.3 kg","green")
        capture("measure-body-composition","Lean Body Mass, 65.3 kg")
        root=assert_card_target(root,"Lean Body Mass")
        # The single metric card action (inline icon is not a second info action)
        # stays on Measure and opens the selected metric information.
        if theme=="dark":
            root=scroll_until(root,"BMI, 27.8",up=True,attempts=14)
            assert not any((n.get("content-desc") or "").startswith("Information about ") and n.get("clickable")=="true" for n in root.iter("node")),"Separate info action still present"
            go("BMI")
            root=scroll_until(root,"Body composition information · BMI")
            require(root,"Overweight range")
            root=scroll_until(root,"BMI 22 comparison")
            require(root,"Class III")
            root=scroll_until(root,"Reference source: CDC adult BMI screening")
            exact_control(root,"Reference source: CDC adult BMI screening",require_clickable=True)
            assert not any("https://" in (n.get("text") or "") for n in root.iter("node")),"Raw BMI reference URL still visible"
            assert any(n.get("content-desc")=="Measure" and n.get("selected")=="true" for n in root.iter("node")), "Info action left Measure"
            root=scroll_until(root,"BFR, 27.1 %",up=True,attempts=14)
            assert not any((n.get("content-desc") or "").startswith("Information about ") and n.get("clickable")=="true" for n in root.iter("node")),"Separate info action still present"
            go("BFR")
            root=scroll_until(root,"Body composition information · BFR")
            require(root,"No validated personal range")
            root=scroll_until(root,"No established personal range")
            root=scroll_until(root,"Reference source: NIH bioimpedance consensus")
            exact_control(root,"Reference source: NIH bioimpedance consensus",require_clickable=True)
            assert not any("https://" in (n.get("text") or "") for n in root.iter("node")),"Raw BFR reference URL still visible"
            assert any(n.get("content-desc")=="Measure" and n.get("selected")=="true" for n in root.iter("node")), "Info action left Measure"
        root=scroll_until(root,"Visceral Fat Index, 11",up=True)
        go("Visceral Fat Index")
        root=scroll_until(root,"Body composition information · Visceral Fat Index")
        assert any(n.get("content-desc")=="Measure" and n.get("selected")=="true" for n in root.iter("node")), "Metric card left Measure"
        root=scroll_until(root,"Trends & History",up=True,attempts=12)
        go("Trends & History")
        go("Weight · 7 days · Select metric or source")
        go("Visceral Fat Index")
        capture("measure-visceral-trend","Visceral Fat Index · 7 days")
        go("Measure")
        go("Trends & History")
        root=scroll_until(root,"Weight · 7 days")
        capture("measure-weight-7-days","Weight · 7 days")
        require(root,"Range change ·")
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
            assert not any((n.get("text") or "") in ("Unchanged","Calculated","BMI-based","BMI 22 reference","Demo sample")
                for n in root.iter("node")), "Redundant body metric card labels remain"
            if visible["BFR"] is not None:
                assert "percentage points" in visible["BFR"].get("content-desc",""), "BFR change is not readable as percentage points"
            if len(seen)==len(expected_cards): break
            shell("input swipe 510 1700 510 650 390");root=wait_ui()
        assert set(expected_cards)==seen,"Missing body metric cards: "+str(set(expected_cards)-seen)
        capture("measure-body-metrics","Lean Body Mass")
        root=assert_card_target(root,"Lean Body Mass")
        root=scroll_until(root,"BMI, 27.6",up=True)
        require(root,"BMI, 27.6")
        root=scroll_until(root,"Weight · 7 days · Select metric or source",up=True,attempts=14)
        go("Weight · 7 days · Select metric or source");go("BMI")
        root=scroll_until(root,"BMI · 7 days",up=True);require(root,"Range change ·");require(root,"Range change")
        go("Measure")
        go("Start measurement")
        # Demo preview is inline, not persisted and uses the existing app page.
        # The controller retains the stable preview long enough to capture.
        for _ in range(3):
            if any("Simulated reading" in (n.get("content-desc") or "") and "90.00 kg" in (n.get("content-desc") or "") for n in root.iter("node")):break
            root=wait_ui()
        capture("measure-inline-demo","90.00 kg")
        require(root,"Simulated reading")
        require(root,"no scale connected")
        assert not any("Reading saved on this phone" in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node")), "Demo presented real saved reading"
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
        capture("body","Interactive body model")
        assert_body_callouts(root)
        assert not any((n.get("content-desc") or "") in ("Show muscle atlas","Show body shape","Model credits") for n in root.iter("node")),"Retired model controls still visible"
        assert not any(n.get("text")=="Key Measurements" for n in root.iter("node")),"Retired Key Measurements panel remains"
        x1,y1,x2,y2=bounds
        y=(y1+y2)//2
        shell("input swipe %d %d %d %d 550"%(x1+(x2-x1)//4,y,x1+3*(x2-x1)//4,y))
        time.sleep(.8);root,_=wait_body_model(wait_ui())
        capture("body-dragged","Interactive body model")
        assert_body_callouts(root)
        go("Reset")
        root=scroll_until(root,"Body View",up=True);root,bounds=wait_body_model(root)
        # A one-finger vertical gesture started on the actual model must move
        # the parent page, not accidentally focus a region or trap scrolling.
        x1,y1,x2,y2=bounds;cx=(x1+x2)//2
        start_y=y1+int((y2-y1)*.72);end_y=y1+int((y2-y1)*.28)
        shell(f"input swipe {cx} {start_y} {cx} {end_y} 500")
        root=wait_ui()
        moved=visible_match(root,"Interactive body model. Rotate by dragging horizontally.")
        if moved is not None:
            after_bounds=tuple(map(int,re.findall(r"\d+",moved.get("bounds"))))
            assert after_bounds[1]<y1-5 or after_bounds[3]<y2-5, "Vertical drag on model did not scroll the page"
        assert_body_callouts(root)
        root=scroll_until(root,"Body View",up=True);root,bounds=wait_body_model(root)
        x1,y1,x2,y2=bounds
        # The larger model can extend a little past the viewport. The GL
        # projection uses its actual layout height, not a clipped XML bound.
        density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
        screen_width=int(re.findall(r"(\d+)x\d+",read_shell("wm size"))[-1])
        model_height=round((540 if screen_width/density<350 else 585)*density)
        model_height=max(model_height,y2-y1)
        aspect=(x2-x1)/model_height
        y_extent=max(.995,.4/aspect)
        waist_y=.5-.25/(2*y_extent)
        target_y=y1+int(waist_y*model_height)
        assert y1<target_y<y2,"Actual waist target not visible"
        shell("input tap %d %d"%((x1+x2)//2,target_y))
        root,_=wait_body_model(wait_ui())
        capture("body-hit","Waist selected measurement · 86.0 cm · -2.3%")
        assert_body_callouts(root,"Waist")
        root=assert_close_body_focus(root)
        root=scroll_until(root,"Edit tape value")
        go("Edit tape value")
        root=scroll_until(root,"Waist in centimeters");tap(root,"Waist in centimeters")
        shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 96")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui()
        root=scroll_until(root,"Preview · 96.0 cm",up=True);capture("body-edit-preview","Preview · 96.0 cm")
        root=scroll_to_control(root,"Cancel");go("Cancel");root=scroll_until(root,"Saved circumference: 86.0 cm",up=True);require(root,"Saved circumference: 86.0 cm")
        if theme=="light":
            root=scroll_to_control(root,"History");go("History");capture("body-tape-history","Waist · Tape history");require(root,"86.0");require(root,"88.0");back()
        root=scroll_to_control(root,"Clear selection");go("Clear selection")
        root=scroll_until(root,"Body View",up=True);root,_=wait_body_model(root);require(root,"Rotate by dragging horizontally.")
        assert not any("selected measurement" in (n.get("content-desc") or "") for n in root.iter("node")),"Cleared callout remains visible"
        capture("body-metrics","Interactive body model")
        assert_body_callouts(root)
        if theme=="dark":
            # Save a different synthetic circumference while the existing model screen is open.
            root=scroll_to_control(root,"Measurements");go("Measurements")
            tap(root,"Waist in centimeters");time.sleep(.3)
            shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 96")
            if "mInputShown=true" in read_shell("dumpsys input_method"): shell("input keyevent BACK")
            root=wait_ui();require(root,"96")
            go("Save measurements");root=scroll_until(root,"Saved locally",up=True);require(root,"Saved locally")
            back();root=scroll_until(root,"Body View",up=True);root,_=wait_body_model(root)
            root=select_body_area(root,"Waist")
            capture("body-current-after-tape","Waist selected measurement · 96.0 cm · +11.6%")
            assert_body_callouts(root,"Waist")
            root=scroll_until(root,"Previous inputs",up=True);go("Previous inputs");root,_=wait_body_model(root)
            capture("body-previous","Waist selected measurement · 86.0 cm · -2.3%")
            assert_body_callouts(root,"Waist")
            go("Reference form");root,_=wait_body_model(root)
            require(root,"Waist selected measurement · 81.7 cm · Reference estimate")
            assert_body_callouts(root,"Waist",reference=True)
            go("Your inputs");root,_=wait_body_model(root)
            require(root,"Waist selected measurement · 96.0 cm · +11.6%")
            # Historical rows must reflect the successful tape edit (not the cancelled preview).
            root=select_body_area(root,"Waist")
            root=scroll_to_control(root,"History");go("History");capture("body-tape-history","Waist · Tape history")
            require(root,"96.0");require(root,"86.0");require(root,"88.0");back()
            root=scroll_to_control(root,"Clear selection");go("Clear selection")
            root=scroll_until(root,"Body View",up=True);root,_=wait_body_model(root)
        root=scroll_to_control(root,"Select areas")
        assert not any((n.get("content-desc") or "") in ("Show muscle atlas","Show body shape","Model credits") or (n.get("text") or "")=="Muscle atlas" for n in root.iter("node")),"Retired body atlas/credits control remains"
        root=scroll_until(root,"Waist-to-Hip Ratio")
        page_swipe(root);root=wait_ui()
        assert not any("Offline body model · tape-based shape" in (n.get("text") or "") or (n.get("content-desc") or "")=="Model credits" for n in root.iter("node")),"Retired body footer remains"
        root=scroll_until(root,"Body View",up=True);root,_=wait_body_model(root)
        go("Zoom in");require(root,"Zoom out");root=scroll_until(root,"Body View",up=True);capture("zoom","Interactive body model");go("Reset")
        go("Side");assert any(n.get("content-desc")=="Side" and n.get("selected")=="true" for n in root.iter("node"))
        root=scroll_until(root,"Body View",up=True);capture("side","Interactive body model")
        go("Back");assert any(n.get("content-desc")=="Back" and n.get("selected")=="true" for n in root.iter("node"))
        root=scroll_until(root,"Body View",up=True);capture("rear","Interactive body model")
        go("Front");root=scroll_until(root,"Body View",up=True)
        previous=next((n for n in root.iter("node") if n.get("content-desc")=="Previous inputs" and n.get("enabled")=="true"),None)
        assert previous is not None,"Seeded actual sample tape history missing Previous inputs"
        go("Previous inputs");root,_=wait_body_model(root)
        assert_body_callouts(root)
        # Reference-only survey dimensions must not invent saved tape values
        # or masquerade as personal input in Current or Previous.
        root=select_body_area(root,"Forearm")
        require(root,"Forearm selected measurement · — · No tape input")
        root=scroll_until(root,"No corresponding tape input");require(root,"No corresponding tape input")
        root=scroll_until(root,"Your inputs",up=True,attempts=12);go("Your inputs");root,_=wait_body_model(scroll_until(root,"Body View",up=True))
        require(root,"Forearm selected measurement · — · No tape input")
        root=scroll_until(root,"No corresponding tape input");require(root,"No corresponding tape input")
        root=scroll_until(root,"Previous inputs",up=True);go("Previous inputs");root,_=wait_body_model(root)
        root=select_body_area(root,"Waist");require(root,"86.0 cm" if theme=="dark" else "88.0 cm")
        assert_body_callouts(root,"Waist")
        go("Reference form");time.sleep(1);root,_=wait_body_model(wait_ui());capture("reference","Waist selected measurement · 81.7 cm · Reference estimate")
        assert_body_callouts(root,"Waist",reference=True)
        root=scroll_to_control(root,"Reset");go("Reset")
        root=scroll_until(root,"Body View",up=True);root,_=wait_body_model(root)
        assert_body_callouts(root,reference=True);capture("body-reference-labels-front","Waist reference label · 81.7 cm")
        # Each new survey-only dimension has independently checked expected
        # demo values, correct measurement kind and selected-only callout.
        for region,(meaning,tag) in REFERENCE_ONLY_DIMENSIONS.items():
            root=select_body_area(root,region)
            assert_body_callouts(root,region,reference=True)
            require(root,region+" selected measurement · "+REFERENCE_DIMENSIONS[region]+" cm · "+tag)
            root=scroll_until(root,meaning+" · Reference estimate");require(root,meaning+" · Reference estimate")
            assert not any(n.get("content-desc")=="Edit tape value" for n in root.iter("node")), "Reference value offered as editable tape"
        root=scroll_until(root,"Body View",up=True,attempts=12)
        root=scroll_to_control(root,"Reset");go("Reset")
        root=scroll_until(root,"Body View",up=True);root,_=wait_body_model(root)
        assert_body_callouts(root,reference=True)
        # The Reference overview also contains a text label named Back;
        # choose the orientation control by its exact accessibility label.
        for _ in range(8):
            button=next((n for n in root.iter("node") if n.get("content-desc")=="Back" and n.get("clickable")=="true" and n.get("enabled")=="true"),None)
            if button is not None:break
            page_swipe(root);root=wait_ui()
        assert button is not None,"Back orientation control missing"
        tap_node(button);root=wait_ui()
        assert any(n.get("content-desc")=="Back" and n.get("selected")=="true" for n in root.iter("node"))
        root=scroll_until(root,"Body View",up=True);root,_=wait_body_model(root)
        assert_body_callouts(root,reference=True);capture("body-reference-labels-back","Waist reference label · 81.7 cm")
        root=scroll_to_control(root,"Front");go("Front")
        root=scroll_to_control(root,"Select areas");go("Select areas");capture("regions","Select areas")
        assert not any(n.get("text")=="Head" or n.get("content-desc")=="Head" for n in root.iter("node")), "Retired Head area remains selectable"
        require(root,"Model options");require(root,"Import body model")
        go("Waist");root=scroll_until(root,"Body View",up=True);capture("selected","Waist selected measurement · 81.7 cm · Reference estimate")
        assert_body_callouts(root,"Waist",reference=True)
        back()
        go("Profile")
        go("Body measurements");capture("tape","Waist")
        assert not any("Record and track body circumference" in (n.get("text") or "") for n in root.iter("node")), "Removed tape subtitle visible"
        root=scroll_until(root,"History (Recent)")
        assert not any("View all tape history" in (n.get("content-desc") or "") for n in root.iter("node")), "Redundant tape history popup remains"
        root=scroll_until(root,"Tape measurement set")
        item=visible_match(root,"Tape measurement set")
        assert item is not None;tap_node(item);root=wait_ui();require(root,"Waist-to-hip ratio:");go("Close")
        if theme=="dark":
            # Exercise the bounded history via actual visible save controls in isolated demo.
            for waist in range(101,117):
                root=scroll_until(root,"Waist in centimeters",up=True)
                tap(root,"Waist in centimeters")
                shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text "+str(waist))
                if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                root=wait_ui();go("Save measurements")
                root=scroll_until(root,"Saved locally",up=True);require(root,"Saved locally")
            root=scroll_until(root,"History (Recent)")
            root=scroll_until(root,"Tape history,")
            viewport=visible_match(root,"Tape history,")
            assert viewport is not None and viewport.get("scrollable")=="true", "16+ history rows must use their own scrolling container"
            root=scroll_until(root,"Waist 88.0 cm",attempts=15)
            old_row=next((n for n in root.iter("node") if (n.get("content-desc") or "").startswith("Tape measurement set") and "Waist 88.0 cm" in (n.get("content-desc") or "")),None)
            assert old_row is not None,"Older tape record not accessible from bounded history"
            tap_node(old_row);root=wait_ui();require(root,"Waist   88.0 cm");go("Close")
        back()
        if theme=="dark":
            # After all original body/history assertions: exercise the actual
            # picker and installed model without changing prior evidence or tape.
            go("Profile");go("3D body view")
            root,_=wait_body_model(root)
            root=import_synthetic_body_model(root)
            root=select_body_area(root,"Waist")
            require(root,"Waist selected measurement · 116.0 cm")
            root=scroll_until(root,"Upper abs (rectus)")
            require(root,"Upper abs (rectus)");require(root,"Lower abs (rectus)");require(root,"Obliques")
            assert not any("Serratus anterior" in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node")), "Retired non-waist muscle remains in Waist legend"
            shot("body-private-waist-legend-dark",root)
            root=scroll_until(root,"Reference form",up=True)
            go("Reference form");root,_=wait_body_model(root)
            require(root,"Waist selected measurement · 81.7 cm · Reference estimate")
            root=scroll_until(root,"Reference weight")
            require(root,"69.7 kg")
            back()
            # Leave/relaunch the process to verify app-private persisted import.
            shell("am force-stop "+PACKAGE)
            shell("am start -W -n "+PACKAGE+"/.MainActivity")
            root=wait_ui()
            go("Profile");go("3D body view")
            root,_=wait_body_model(root)
            require(root,"Private sculpt. Drag horizontally to rotate")
            root=select_body_area(root,"Waist")
            require(root,"Waist selected measurement · 116.0 cm")
            root=scroll_until(root,"History")
            go("History");require(root,"116.0")
            # Older readings are below the native history dialog's visible viewport.
            for attempt in range(16):
                if visible_match(root,"88.0 cm") is not None:break
                if attempt==15:break
                scroll=next((n for n in root.iter("node")
                             if n.get("class")=="android.widget.ScrollView"
                             and n.get("scrollable")=="true"),None)
                assert scroll is not None,"Older waist history not reachable"
                x1,y1,x2,y2=map(int,re.findall(r"\d+",scroll.get("bounds")))
                x=(x1+x2)//2
                shell(f"input swipe {x} {y1+int(.8*(y2-y1))} {x} {y1+int(.2*(y2-y1))} 390")
                root=wait_ui()
            assert visible_match(root,"88.0 cm") is not None,"Original waist tape missing after private import"
            back()
            print("Private FTAB picker, reference estimate, restart persistence and unchanged tape history passed.",flush=True)
            root=validate_private_region_gradients(root)
            back()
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
        for title,slug in [("Meal","meal"),("Water","water"),("Workout Stats","workout"),("Sleep","sleep-entry")]:
            go("Quick add");go(title)
            if title=="Meal":
                capture("meal-import","Energy")
                root=scroll_until(root,"Breakfast");require(root,"Breakfast")
                # More retains Sources and More nutrients, while Trends is
                # deliberately removed without affecting the Add Meal form.
                go("Nutrition options");require(root,"Nutrition sources");require(root,"More nutrients")
                assert not any((n.get("text") or "")=="Nutrition trends" for n in root.iter("node")), "Removed Nutrition trends menu item remains"
                go("Nutrition sources");capture("writers","Sample records only");back()
                go("Add meal")
                capture(slug,"Save entry")
                assert_compact_dialog_actions(root,"Save entry")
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
                goal_action=next(n for n in root.iter("node") if n.get("content-desc")=="Edit water goal" and n.get("clickable")=="true")
                ring_node=require(root,"Today's Intake · 1.5 L · Target 2.0 L · 75% of goal")
                gb=tuple(map(int,re.findall(r"\d+",goal_action.get("bounds"))));rb=tuple(map(int,re.findall(r"\d+",ring_node.get("bounds"))))
                assert gb[0]>rb[0] and gb[1]<rb[3],"Water goal editor must be at the intake ring's top right"
                go("Edit water goal");require(root,"Water target (L)");tap(root,"Water target (L)")
                shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 3")
                if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                root=wait_ui();go("Save");require(root,"Target 3.0 L · 50% of goal")
                go("Edit water goal");tap(root,"Water target (L)")
                shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text 2")
                if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                root=wait_ui();go("Save");require(root,"Target 2.0 L · 75% of goal")
                require(root,"+250 mL");require(root,"+500 mL");require(root,"+750 mL")
                go("Previous water day");require(root,"Daily intake · 2.0 L");require(root,"100% of goal")
                go("Next water day");require(root,"Today's Intake · 1.5 L")
                go("Monthly");capture("water-monthly","Monthly overview")
                require(root,"55.4 L");require(root,"Goal met days · 20 of 23 recorded days");require(root,"23 of 23 elapsed days recorded")
                go("Previous water month");require(root,"December 2024")
                go("Next water month");require(root,"January 2025")
                date_label=f"{DEMO_DATE.strftime('%a')}, {DEMO_DATE.day} {DEMO_DATE.strftime('%b %Y')}"
                go(date_label+" · 1.5 L · Below goal")
                root=scroll_until(root,"Selected day: ");require(root,"1.5 L");require(root,"75% of goal · Manual")
                require(root,"Selected day: "+date_label)
                assert not any(n.get("content-desc")=="Open selected water day" for n in root.iter("node")),"Duplicate View daily log action remains"
                root=scroll_to_control(root,"Daily",up=True);go("Daily");require(root,"Today's Intake · 1.5 L")
                root=scroll_until(root,"3 individual entries");capture("water-entries","3 individual entries")
                assert not any(n.get("content-desc")=="Manage water entries" for n in root.iter("node")),"Redundant global water editor remains"
                assert not any(n.get("content-desc")=="Edit water history" for n in root.iter("node")),"Duplicate Water Log pencil remains"
                for time_label in ("2:14 PM","11:10 AM","8:15 AM"):
                    root=scroll_until(root,"Water entry · "+str(DEMO_DATE.day)+" Jan · "+time_label+" · 500 mL")
                # Edit one exact manual record (three entries have identical amounts).
                first="Water entry · "+str(DEMO_DATE.day)+" Jan · 2:14 PM · "
                root=scroll_until(root,first+"500 mL");go(first+"500 mL")
                require(root,"Edit water")
                def save_enabled(expected):
                    node=next(n for n in root.iter("node") if n.get("text")=="Save" and n.get("clickable")=="true")
                    assert (node.get("enabled")=="true")==expected,"Save state does not reflect valid changed value"
                def replace_water(value):
                    nonlocal root
                    tap(root,"Water (L)")
                    shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text "+value)
                    if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                    root=wait_ui()
                save_enabled(False)
                replace_water("0.65");save_enabled(True)
                replace_water("0.5");save_enabled(False)
                replace_water("0");save_enabled(False)
                replace_water("0.65");save_enabled(True);go("Save")
                root=scroll_until(root,first+"650 mL");require(root,first+"650 mL")
                for time_label in ("11:10 AM","8:15 AM"):
                    root=scroll_until(root,"Water entry · "+str(DEMO_DATE.day)+" Jan · "+time_label+" · 500 mL")
                root=scroll_until(root,first+"650 mL",up=True);go(first+"650 mL")
                replace_water("0.5");go("Save")
                root=scroll_until(root,first+"500 mL");require(root,"3 individual entries")
                # Add a new isolated entry and delete only it, with confirmation.
                root=scroll_until(root,"+250 mL",up=True);go("+250 mL")
                root=scroll_until(root,"4 individual entries")
                for _ in range(10):
                    new_records=[n.get("content-desc") for n in root.iter("node")
                        if n.get("clickable")=="true" and (n.get("content-desc") or "").startswith("Water entry · ") and (n.get("content-desc") or "").endswith("250 mL")]
                    if new_records:break
                    page_swipe(root);root=wait_ui()
                assert len(new_records)==1,"Expected one new isolated 250 mL record"
                new_record=new_records[0]
                go(new_record);save_enabled(False);go("Delete record");require(root,"Delete this record?")
                go("Cancel");require(root,"Edit water");go("Delete record");go("Delete")
                root=scroll_until(root,"3 individual entries")
                root=scroll_until(root,first+"500 mL");require(root,first+"500 mL")
                root=scroll_until(root,"Log custom water amount",up=True)
                go("Log custom water amount");capture("water-entry","Water amount");require(root,"Water unit");require(root,"Save entry");go("Cancel");back()
            elif title=="Workout Stats":
                capture("workout","Today's Workout")
                require(root,"No target")
                assert not any(n.get("content-desc")=="Workout planner" for n in root.iter("node")), "Workout Stats must not use the removed intermediate planner action"
                goal_node=require(root,"Workout duration · 45 min")
                goal_box=tuple(map(int,re.findall(r"\d+",goal_node.get("bounds"))))
                def within_goal(n):
                    x1,y1,x2,y2=map(int,re.findall(r"\d+",n.get("bounds")))
                    return goal_box[0]<=x1<x2<=goal_box[2] and goal_box[1]<=y1<y2<=goal_box[3]
                assert any(n.get("text")=="45" and within_goal(n) for n in root.iter("node")), "Workout duration number missing from its ring"
                assert any(n.get("text")=="min" and within_goal(n) for n in root.iter("node")), "Workout duration unit must be separately visible in its ring"
                weekly_node=require(root,"Weekly recorded minutes.")
                gb=tuple(map(int,re.findall(r"\d+",goal_node.get("bounds"))))
                wb=tuple(map(int,re.findall(r"\d+",weekly_node.get("bounds"))))
                assert gb[2]<=wb[0] and gb[1]<wb[3] and wb[1]<gb[3], "Workout goal and weekly chart must share one row"
                # The no-goal calendar must show recorded checkmarks, not imply a target.
                go("Monthly");root=scroll_until(root,"Recorded workout duration (minutes)")
                root=scroll_until(root,"Thu, 23 Jan 2025 · 45 min · Recorded · ✓")
                require(root,"Thu, 23 Jan 2025 · 45 min · Recorded · ✓")
                require(root,"Sun, 19 Jan 2025 · No record · ×")
                root=scroll_until(root,"Workout calendar legend · ✓ Recorded")
                require(root,"Workout calendar legend · × No record")
                root=scroll_to_control(root,"Daily",up=True);go("Daily")
                go("Set workout goal")
                tap(root,"Workout goal (minutes)");shell("input text 60")
                if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                root=wait_ui();go("Save goal")
                capture("workout-goal","Workout duration · 45 min · Goal 60 min · 75 percent of goal")
                assert any(n.get("text")=="60 min goal" for n in root.iter("node")), "Workout Stats must visibly show actual goal duration"
                assert not any(n.get("text")=="75% of goal" for n in root.iter("node")), "Old visible percentage target remains"
                go("Previous workout day")
                capture("workout-past","Workout duration · 30 min · Goal 60 min · 50 percent of goal")
                go("Next workout day");require(root,"Workout duration · 45 min")
                go("Monthly");capture("workout-monthly","Monthly overview")
                require(root,"Goal met days");root=scroll_until(root,"Recorded workout duration (minutes)");require(root,"Recorded workout duration (minutes)")
                go("Previous workout month");require(root,"December 2024")
                go("Next workout month");require(root,"January 2025")
                previous_label="Wed, 22 Jan 2025"
                require(root,previous_label+" · 30 min · Recorded below goal · ◐")
                go(previous_label+" · 30 min · Recorded below goal · ◐")
                root=scroll_until(root,"Selected day: "+previous_label)
                require(root,"30 min");require(root,"50% of goal")
                root=scroll_to_control(root,"Daily",up=True);go("Daily");require(root,"Workout duration · 30 min")
                go("Add Workout");capture("workout-entry","Duration (minutes)")
                require(root,"Workout date ·");require(root,"Save entry");assert_compact_dialog_actions(root,"Save entry");go("Cancel")
                require(root,"Workout duration · 30 min")
                go("Add Workout");tap(root,"Duration (minutes)");shell("input text 12")
                if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
                root=wait_ui();go("Save entry")
                require(root,"Workout duration · 12 min · Goal 60 min · 20 percent of goal")
                root=scroll_until(root,"Workout, 12 min");require(root,"Workout, 12 min")
                assert not any(n.get("text") in ("Workout History","Synced daily total · 45 min","Sample data · not added to manual sessions") or " · Manual entry" in (n.get("text") or "") for n in root.iter("node")),"Removed duplicate Workout rows remain"
                root=scroll_until(root,"Next workout day",up=True);go("Next workout day")
                require(root,"Workout duration · 45 min")
                go("Edit workout goal");go("Clear goal");require(root,"No target");back()
            else:
                require(root,"Sleep Duration");root=scroll_until(root,"Manual Log");go("Manual Log")
                require(root,"Sleep entry date ·");require(root,"Sleep duration (hours)");require(root,"Hours")
                root=scroll_until(root,"Save entry");capture(slug,"Save entry")
                assert not any((n.get("text") or n.get("content-desc")) in ("Name","Saved records","Synced daily totals") or (n.get("text") or "").startswith("Latest entry") for n in root.iter("node")),"Retired sleep entry fields remain"
                root=scroll_until(root,"Sleep entry date ·",up=True)
                tap_node(require(root,"Sleep entry date ·"));root=wait_ui()
                assert any(n.get("package")=="com.fittrack.healthbridge" and ("DatePicker" in (n.get("class") or "") or "CalendarView" in (n.get("class") or "") or "date_picker" in (n.get("resource-id") or "")) for n in root.iter("node")),"Native sleep date picker failed to open"
                back();require(root,"Sleep entry date ·");back();back()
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
        root=assert_habit_scroll_header(root,"Habits","Daily Completion","habits-header-scrolled-"+theme)
        root=scroll_until(root,"Weekly Completion Trend");require(root,"Weekly Completion Trend")
        # When all three are visible, their vertical placement must be ring, chart, tabs.
        ordered=[next((n for n in root.iter("node") if n.get("text")==text),None) for text in ("Daily Completion","Weekly Completion Trend","Daily")]
        if all(n is not None for n in ordered):
            tops=[int(re.findall(r"\d+",n.get("bounds"))[1]) for n in ordered]
            assert tops==sorted(set(tops)),f"Habits sections out of order: {tops}"
        root=scroll_until(root,"List of Habits");require(root,"List of Habits")
        root=scroll_until(root,"Details Move 8,000+ steps");capture("habits-list","Details Move 8,000+ steps")
        require(root,"Open habit Move 8,000+ steps")
        root=scroll_until(root,"8,420 / 8,000");require(root,"8,420 / 8,000")
        # Fixed status and details columns must have the same horizontal
        # coordinates across automatic markers and real manual checkboxes.
        eyes,statuses={},{}
        def collect_habit_columns(view):
            for node in view.iter("node"):
                desc=node.get("content-desc") or ""
                coords=list(map(int,re.findall(r"\d+",node.get("bounds") or "")))
                if len(coords)!=4 or coords[2]<=coords[0] or coords[3]<=coords[1]:continue
                if desc.startswith("Details ") and node.get("clickable")=="true":eyes[desc]=(coords[0],coords[2])
                if desc.startswith("Habit status ") or (desc.startswith("Complete ") and node.get("class")=="android.widget.CheckBox"):
                    statuses[desc]=(coords[0],coords[2])
            assert not any((node.get("text") or "").startswith(("Automatic ·","Manual ·","Manual amount ·")) for node in view.iter("node")), "Old mode/status subtitle is visible"
        collect_habit_columns(root)
        root=scroll_until(root,"Details Drink 2.0 L water");collect_habit_columns(root)
        assert len(eyes)>=2 and len(statuses)>=2,(eyes,statuses)
        assert len(set(eyes.values()))==1 and len(set(statuses.values()))==1,(eyes,statuses)
        assert next(iter(statuses.values()))[1]<=next(iter(eyes.values()))[0],(eyes,statuses)
        root=scroll_until(root,"+ Add habit")
        assert not any(n.get("text") in ("Habit history","Habit Details") for n in root.iter("node"))
        go("+ Add habit");capture("habit-new","Create habit");require(root,"Icon")
        assert not any((n.get("content-desc") or n.get("text") or "") in ("Icon / emoji","Description (optional)") for n in root.iter("node"))
        # Dialog actions keep equal minimum sizing and a real gap.
        cancel=visible_match(root,"Cancel");save=visible_match(root,"Save")
        assert cancel is not None and save is not None
        cb=list(map(int,re.findall(r"\d+",cancel.get("bounds"))));sb=list(map(int,re.findall(r"\d+",save.get("bounds"))))
        horizontal=max(sb[0]-cb[2],cb[0]-sb[2]);vertical=max(sb[1]-cb[3],cb[1]-sb[3])
        assert max(horizontal,vertical)>0,(cb,sb)
        root=scroll_until(root,"Choose Water icon")
        icon_nodes=[n for n in root.iter("node") if (n.get("content-desc") or "").startswith("Choose ") and (n.get("content-desc") or "").endswith(" icon")]
        assert icon_nodes and all(n.get("class")=="android.widget.FrameLayout" and not n.get("text") for n in icon_nodes), "Icon choices must be native icon containers, never emoji text"
        go("Choose Water icon")
        assert any(n.get("content-desc")=="Choose Water icon" and n.get("selected")=="true" for n in root.iter("node"))
        root=scroll_until(root,"Selected: Water");capture("habit-icon-preset","Selected: Water")
        go("Cancel")
        root=scroll_until(root,"Weekly",up=True)
        go("Weekly");root=scroll_until(root,"Weekly Habits");capture("habits-week","Weekly Habits")
        root=scroll_until(root,"recorded-day completion")
        completion_nodes=[n for n in root.iter("node") if re.fullmatch(r"(\d+)% recorded-day completion, (.+)",n.get("content-desc") or "")]
        assert completion_nodes, "Missing accessible habit performance bands"
        for n in completion_nodes:
            result=re.fullmatch(r"(\d+)% recorded-day completion, (.+)",n.get("content-desc") or "")
            percent=int(result.group(1))
            expected=("Below half" if percent<50 else "Moderate completion" if percent<75 else "High completion" if percent<100 else "Full completion")
            assert n.get("text")==f"{percent}%" and result.group(2)==expected,(n.get("text"),n.get("content-desc"))
        root=scroll_until(root,"Monthly",up=True)
        go("Monthly");root=scroll_until(root,"Monthly Habits");capture("habits-month","Monthly Habits")
        root=scroll_until(root,"recorded-day completion")
        completion_nodes=[n for n in root.iter("node") if re.fullmatch(r"(\d+)% recorded-day completion, (.+)",n.get("content-desc") or "")]
        assert completion_nodes, "Missing accessible habit performance bands"
        for n in completion_nodes:
            result=re.fullmatch(r"(\d+)% recorded-day completion, (.+)",n.get("content-desc") or "")
            percent=int(result.group(1))
            expected=("Below half" if percent<50 else "Moderate completion" if percent<75 else "High completion" if percent<100 else "Full completion")
            assert n.get("text")==f"{percent}%" and result.group(2)==expected,(n.get("text"),n.get("content-desc"))
        root=scroll_to_control(root,"Daily",up=True);go("Daily")
        go("Details Move 8,000+ steps");capture("habit-detail","Habit Detail")
        month_label=DEMO_DATE.strftime("%B %Y")
        go("Change habit date range · "+month_label);go("Custom");capture("habit-range","Custom date range");go("Cancel")
        go("Change habit date range · "+month_label);go("30 days")
        chosen=DEMO_DATE-datetime.timedelta(days=1)
        day_label=f"{chosen.day} {chosen.strftime('%b %Y')}"
        go(day_label+" · Missed")
        # The unexpanded detail can fit a tall viewport without any scrolling.
        # Opening a real calendar day adds its record panel and recreates the
        # user's reported long-content scroll scenario. Return to the top before
        # exercising the same strict partial-scroll/pixel/accessible-bounds checks.
        root=scroll_until(root,"Selected day")
        require(root,day_label)
        page_swipe(root,up=True);root=wait_ui()
        root=assert_habit_scroll_header(root,"Habit Detail","Progress (Today)","habit-detail-header-scrolled-"+theme)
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
        root=wait_ui();root=scroll_until(root,"Choose Water icon");go("Choose Water icon")
        assert any(n.get("content-desc")=="Choose Water icon" and n.get("selected")=="true" for n in root.iter("node"))
        root=scroll_until(root,"Tracking mode");tap(root,"Tracking mode");root=wait_ui()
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
        root=scroll_until(root,"Choose Water icon")
        assert any(n.get("content-desc")=="Choose Water icon" and n.get("selected")=="true" for n in root.iter("node")), "Saved vector icon did not persist"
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
        # Archiving removes the goal without erasing the shared target or amount.
        go("Habits");go("Details Swimming");root=scroll_until(root,"Edit habit",up=True);go("Edit habit")
        go("Archive habit");require(root,"Archive habit?");go("Archive habit")
        go("Quick add");go("Goals & Plan");root=scroll_until(root,"Workout target",attempts=10)
        # Reach the end of Goals, where active custom goals are appended.
        shell("input swipe 510 1750 510 500 400");root=wait_ui()
        assert not any((n.get("content-desc") or "").startswith("Swimming target,") for n in root.iter("node")), "Archived habit still exposed as goal"
        go("Habits");root=scroll_to_control(root,"Archived habits",attempts=10);go("Archived habits")
        go("Details Swimming");root=scroll_until(root,"Edit habit",up=True);go("Edit habit")
        go("Restore habit");require(root,"Restore habit?");go("Restore habit")
        # Return to the same record and verify both target and earlier actual.
        go("Quick add");go("Goals & Plan");root=scroll_until(root,"Swimming target, 0.5 km")
        matches=[n for n in root.iter("node") if (n.get("content-desc") or "")=="Swimming target, 0.5 km"]
        assert len(matches)==1,"Restored custom goal duplicated or missing"
        go("Habits");go("Details Swimming");root=scroll_until(root,"0.5 / 0.5 km");require(root,"0.5 / 0.5 km")
        # Remove the isolated created test habit, keeping all prior demo records.
        root=scroll_until(root,"Edit habit",up=True);go("Edit habit")
        go("Delete habit");require(root,"Delete Swimming?");go("Delete")
        # Real Home regression: a configured Morning icon is independent of a
        # pending check, and a missed outcome remains in history, not the queue.
        root=scroll_until(root,"+ Add habit");go("+ Add habit")
        tap(root,"Habit name");shell("input text Wake%sup%s7%sAM")
        if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        root=wait_ui();root=scroll_until(root,"Choose Morning icon");go("Choose Morning icon")
        assert any(n.get("content-desc")=="Choose Morning icon" and n.get("selected")=="true" for n in root.iter("node"))
        go("Save");go("Home")
        assert "4 of 6 tracked" in require(root,"Daily habit consistency").get("content-desc","")
        wake="Wake up 7 AM"
        root=scroll_until(root,"Mark "+wake+" complete",attempts=10)
        row=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith(wake+", Manual pending"))
        assert "habit icon: Morning" in row.get("content-desc",""), "Configured habit icon is not independent of status"
        capture("home-habit-pending","Mark "+wake+" complete")
        go(wake);go("23 Jan 2025 · Pending")
        root=scroll_until(root,"Mark missed");go("Mark missed")
        root=scroll_until(root,"Selected day");require(root,"Missed")
        root=scroll_until(root,"23 Jan 2025 · Missed",up=True)
        capture("habit-missed-history","23 Jan 2025 · Missed")
        go("Home")
        assert "4 of 6 tracked" in require(root,"Daily habit consistency").get("content-desc","")
        root=scroll_until(root,"Today's habits")
        # The known pending mindfulness item is still present, while the missed
        # manual habit no longer has a Home row or mark-complete action.
        root=scroll_until(root,"5 min mindfulness",attempts=10)
        shell("input swipe 510 1750 510 570 400");root=wait_ui()
        require(root,"5 min mindfulness")
        assert not any(wake in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node")), "Missed habit still exposed on Home"
        capture("home-habit-missed-hidden","5 min mindfulness")
        go("Habits");go("Details "+wake)
        root=scroll_until(root,"23 Jan 2025 · Missed")
        require(root,"23 Jan 2025 · Missed")
        root=scroll_until(root,"Edit habit",up=True);go("Edit habit")
        go("Delete habit");require(root,"Delete "+wake+"?");go("Delete")
    if contains_section("analytics"):
        go("Measure");go("Trends & History")
        root=scroll_until(root,"Weight · 7 days")
        capture("analytics","Weight · 7 days")
        root=scroll_until(root,"30 days",up=True)
        go("30 days");require(root,"Weight · 30 days")
        require(root,"90 days");require(root,"365 days")
        go("Custom date range");require(root,"Start date");require(root,"End date")
        # Dates must be separate non-clickable labels above actual picker controls.
        nodes=list(root.iter("node"))
        for field_name in ("Start date","End date"):
            field_label=next(n for n in nodes if n.get("text")==field_name and n.get("clickable")!="true")
            field_control=next(n for n in nodes if (n.get("content-desc") or "").startswith(field_name+" · ") and n.get("clickable")=="true")
            label_bounds=list(map(int,re.findall(r"\d+",field_label.get("bounds",""))))
            control_bounds=list(map(int,re.findall(r"\d+",field_control.get("bounds",""))))
            assert label_bounds[3]<=control_bounds[1],f"{field_name} label must be above its date field"
        assert_compact_dialog_actions(root,"Apply")
        go("Apply");require(root,"Custom range ·");require(root,"Weight chart. No point selected")
        go("30 days");require(root,"Weight chart. No point selected")
        go("Weight · 30 days · Select metric or source")
        require(root,"Metric and source")
        go("Manual weight");capture("manual-chart","Manual weight · 30 days")
        require(root,"Sample manual entries")
        go("Scale weight");scroll_selected("Scale weight");selected("Scale weight")
        go("BMI");require(root,"BMI · 30 days");require(root,"BMI chart. No point selected")
        require(root,"Sample scale readings")
        # The selected BMI number and range delta have adjacent layout positions,
        # while recorded-days remains independently available.
        scroll_selected("BMI")
        bmi_card=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith("BMI, "))
        assert "BMI screening:" in (bmi_card.get("content-desc") or ""), "Missing supported adult BMI screening context"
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
        capture("steps-history","Steps total · 8,420 steps");assert_steps_summary(root,"8,420 steps")
        require(root,"105% of daily goal");require(root,"Calories, 269 kcal");require(root,"Distance, No shared record")
        go("Previous step period");require(root,"7,518 steps")
        go("Next step period");require(root,"8,420 steps")
        go("Weekly");require(root,"54,404 steps")
        go("Activity sources and estimates");root=scroll_step_info(root,"7 of 7 days recorded");require(root,"7 of 7 days recorded");go("Done")
        go("Walking calories activity");capture("steps-metric-toggle","Walking calories (estimated)")
        require(root,"Choose steps date, Thu, 23 Jan 2025")
        assert any((n.get("text")=="Weekly" or n.get("content-desc")=="Weekly") and n.get("selected")=="true" for n in root.iter("node")), "Activity period reset on metric switching"
        root=scroll_until(root,"Walking calories trend")
        assert not any((n.get("text") or "")=="920 kcal" for n in root.iter("node")), "Food calories must not be presented as walking calories"
        root=scroll_until(root,"Steps activity",up=True);go("Steps activity");require(root,"54,404 steps")
        go("Monthly");require(root,"240,781 steps")
        go("Activity sources and estimates");root=scroll_step_info(root,"30 of 30 days recorded");require(root,"30 of 30 days recorded");go("Done")
        go("Daily");require(root,"8,420 steps")
        assert_steps_summary(root,"8,420 steps");require(root,"Calories, 269 kcal");require(root,"Distance, No shared record")
        assert not any((n.get("text") or "")=="920 kcal" for n in root.iter("node")), "Food calories must not be presented as calories burned"
        go("Activity sources and estimates");capture("steps-source-info","Choose steps source")
        require(root,"Health Connect combined");require(root,"8,420 steps");require(root,"Sample Samsung Health");require(root,"8,100 steps")
        root=scroll_step_info(root,"Estimated walking calories");require(root,"Estimated walking calories");root=scroll_step_info(root,"No shared record",up=True);require(root,"No shared record")
        root=scroll_step_info(root,"Sample Samsung Health",up=True);go("Sample Samsung Health");go("Done");require(root,"8,100 steps")
        go("Home");root=scroll_until(root,"Steps, 8,100");require(root,"Steps, 8,100")
        tile=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith("Steps, 8,100"))
        assert "Sample Samsung Health" not in (tile.get("content-desc") or ""), "Selected source must not appear on Home"
        tap_node(tile);root=wait_ui();go("Activity sources and estimates")
        go("Health Connect combined");go("Done");require(root,"8,420 steps")
        root=scroll_until(root,"Steps trend");require(root,"Daily recorded steps · Last 7 days")
        root=scroll_until(root,"Daily step history");require(root,"January 2025")
        root=scroll_until(root,"Thu, 23 Jan 2025 · 8,420 steps")
        def step_cell(prefix):
            nonlocal root
            for _ in range(8):
                for n in root.iter("node"):
                    if (n.get("content-desc") or "").startswith(prefix) and n.get("clickable")=="true":
                        return n
                page_swipe(root);root=wait_ui()
            raise AssertionError("Missing clickable step-history cell "+prefix)
        current=step_cell("Thu, 23 Jan 2025 · 8,420 steps").get("content-desc") or ""
        assert "105 percent of goal" in current and "Goal met" in current,current
        previous=step_cell("Wed, 22 Jan 2025 · 7,518 steps")
        desc=previous.get("content-desc") or ""
        assert "94 percent of goal" in desc and "Below goal" in desc,desc
        assert require(root,"Fri, 24 Jan 2025 · Future date").get("clickable")!="true"
        capture("steps-history-calendar","Thu, 23 Jan 2025 · 8,420 steps")
        tap_node(previous);root=wait_ui();require(root,"Steps total · 7,518 steps")
        # Jan 22's latest demo weight is its 07:30 manual 89.6 kg, after
        # the 06:30 scale reading. Own-date walking estimate: 7518 steps,
        # 178 cm height, 40% step length and 0.5 kcal/kg/km -> 239.806 -> 240.
        expected_previous_kcal=round(7518*(178/100*.40)/1000*.50*89.6)
        assert expected_previous_kcal==240
        require(root,f"Calories, {expected_previous_kcal} kcal")
        root=scroll_until(root,"Daily step history");go("Previous steps history month");require(root,"December 2024")
        go("Next steps history month");require(root,"January 2025")
        root=scroll_until(root,"Thu, 23 Jan 2025 · 8,420 steps")
        tap_node(require(root,"Thu, 23 Jan 2025 · 8,420 steps"));root=wait_ui();require(root,"8,420 steps");require(root,"269 kcal")
        go("Home");root=scroll_until(root,"Calories, 920")
        tile=next(n for n in root.iter("node") if n.get("content-desc","").startswith("Calories,"))
        tap_node(tile);root=wait_ui();require(root,"Nutrition")
        capture("calories-history","Energy");require(root,"920 kcal")
        root=scroll_to_control(root,"Monthly",up=True);go("Monthly");require(root,"Monthly overview")
        root=scroll_until(root,"Days with records");require(root,"Days with records")
        go("Profile");go("Reports");capture("reports","Weekly")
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
        go("Quick add");go("Workout Stats");capture("goals-workout-shared","Goal 42 min")
        go("Profile")
    if contains_section("profile"):
        go("Profile")
        require(root,"Age, 32 years");require(root,"Height, 178 cm");require(root,"Sex, Male")
        pencils=[n for n in root.iter("node") if n.get("content-desc")=="Edit profile" and n.get("clickable")=="true"]
        assert len(pencils)==1, "Expected one Profile pencil edit action"
        assert not any(n.get("text")=="Physical details" for n in root.iter("node")), "Redundant Physical details heading remains"
        pencil_bounds=tuple(map(int,re.findall(r"\d+",pencils[0].get("bounds"))))
        density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
        assert min(pencil_bounds[2]-pencil_bounds[0],pencil_bounds[3]-pencil_bounds[1])>=round(48*density)-1
        assert not any(n.get("text")=="Edit profile" for n in root.iter("node")), "Large Edit profile text button remains"
        assert not any(n.get("text") in ("My Goal","Goals & Plan","Goals & plan") or (n.get("content-desc") or "").startswith("Goals & plan,") for n in root.iter("node")), "Old Profile goals control remains"
        go("Edit profile");capture("display-name","Edit profile")
        assert_compact_dialog_actions(root,"Save profile")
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
        go("Profile")
        root=assert_card_target(root,"AI Share, Share a local progress summary")
        go("AI Share, Share a local progress summary");capture("ai-share-range","Last 7 days")
        for label in ("Last 7 days","Last 30 days","Last 6 months","Last 1 year"):require(root,label)
        go("Last 7 days");capture("ai-share-preview","AI Share preview")
        require(root,"DEMO / SAMPLE DATA ONLY");require(root,"nothing is sent automatically")
        require(root,"Share with ChatGPT");require(root,"Copy summary");root=native_button(root,"Cancel")
        assert focused(),"Canceling local AI Share preview must keep FitTrack foreground"
        root=assert_card_target(root,"Data export & backup, Private local records")
        go("Data export & backup")
        capture("privacy","Restore Data");require(root,"Export Data")
        go("Export local data");require(root,"Restore Data");assert focused(), "Demo backup export escaped FitTrack"
        go("Restore scale & manual entries");require(root,"Export Data");assert focused(), "Demo restore escaped FitTrack"
        go("Close")
        go("Settings");go("Advanced scale diagnostics");capture("advanced","Scan 12 seconds");require(root,"Scale history import / export");back()
    if contains_section("sync"):
        # Demo manual sync is safely blocked; do not leave demo, authenticate,
        # request real data, or simulate a network/health sync completion.
        go("Home");require(root,"Exit demo");require(root,"Daily habit consistency")
        assert_header_visual_balance(root)
        go("Manual sync");require(root,"Exit demo");require(root,"Daily habit consistency")
        exact_control(root,"Manual sync",require_clickable=True)
        assert not any((n.get("content-desc") or "") in ("Sync in progress","Account email","Account password","Enable cloud sync") or (n.get("text") or "") in ("Sign in","Enable cloud sync") for n in root.iter("node")),"Demo manual sync unexpectedly started real sync/auth"
        capture("manual-sync-demo-isolated","Daily habit consistency")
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
        assert_compact_dialog_actions(root,"Save")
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
        root=scroll_to_control(root,"Daily",up=True);go("Daily")
        go("Nutrition options");go("More nutrients");capture("nutrition-daily-nutrients","More nutrients");go("Close")
        root=scroll_until(root,"Breakfast",up=True)
        go("Breakfast");capture("nutrition-meal-detail","Meal detail");go("Close")
        root=scroll_until(root,historical_label,up=True);go("›")
        require(root,f"{today.strftime('%a')}, {today.day} {today.strftime('%b %Y')}")
        root=scroll_until(root,"Lunch")
        go("Lunch");capture("nutrition-meal-detail-reference","Meal detail");require(root,"Lunch");require(root,"410 kcal")
        # The demo sugar record deliberately includes floating-point noise.
        # Verify the rendered value rather than only requiring its label.
        root=scroll_until(root,"6.1 g")
        assert any(n.get("text")=="6.1 g" for n in root.iter("node")), "Imported nutrient precision not bounded"
        go("Close")
    if contains_section("home"):
        go("Home")
        root=scroll_until(root,"7h 20m")
        tile=next(n for n in root.iter("node") if n.get("content-desc","").startswith("Sleep,"))
        tap_node(tile);root=wait_ui();capture("sleep","Sleep Duration · 7h 20m · Target 7.5–9 h · Below goal")
        go("Previous sleep day");require(root,"Sleep Duration · 7h 30m");require(root,"Goal met")
        go("Next sleep day");require(root,"Sleep Duration · 7h 20m")
        go("Sleep Goal");capture("sleep-goal-editor","Minimum sleep (hours)");require(root,"Maximum sleep (hours)")
        def set_sleep_field(label,value):
            tap(root,label)
            shell("input keyevent KEYCODE_MOVE_END; input keyevent KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL KEYCODE_DEL; input text "+value)
            if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
        set_sleep_field("Minimum sleep (hours)","8");root=wait_ui()
        set_sleep_field("Maximum sleep (hours)","8.5");root=wait_ui()
        go("Save");require(root,"Target 8–8.5 h")
        go("Quick add");go("Goals & Plan")
        root=scroll_until(root,"Sleep target, 8–8.5 h");go("Sleep target, 8–8.5 h")
        require(root,"Due date (optional)")
        set_sleep_field("Minimum sleep (hours)","7");root=wait_ui()
        set_sleep_field("Maximum sleep (hours)","9");root=wait_ui()
        go("Save");require(root,"Sleep target, 7–9 h")
        go("Home")
        root=scroll_until(root,"7h 20m")
        tile=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith("Sleep,"))
        tap_node(tile);root=wait_ui();require(root,"Target 7–9 h");require(root,"Goal met")
        go("Sleep Goal");set_sleep_field("Minimum sleep (hours)","7.5");root=wait_ui()
        set_sleep_field("Maximum sleep (hours)","9");root=wait_ui()
        go("Save");require(root,"Target 7.5–9 h")
        go("Monthly");capture("sleep-monthly","Monthly overview")
        require(root,"Goal met days · 8 of 23 recorded days")
        for retired in ("15 below goal","23 of 23 elapsed days recorded"):
            assert not any(retired in (n.get("text") or "") for n in root.iter("node")), "Removed Sleep overview explanatory line remains"
        for title in ("Average sleep","Days with records","Sleep goal"):
            require(root,title)
        require(root,"23/23")
        go("Previous sleep month");require(root,"December 2024")
        go("Next sleep month");require(root,"January 2025")
        previous=DEMO_DATE-datetime.timedelta(days=1)
        date_label=f"{previous.strftime('%a')}, {previous.day} {previous.strftime('%b %Y')}"
        go(date_label+" · 7h 30m · Goal met")
        root=scroll_until(root,"Selected day: Wed");require(root,"7h 30m")
        root=scroll_until(root,"Wearable (Demo)");require(root,"Wearable (Demo)")
        capture("sleep-history","Wearable (Demo)")
        assert not any("Open selected sleep day" in (n.get("content-desc") or "") for n in root.iter("node")), "Removed View daily log button remains"
        root=scroll_to_control(root,"Daily",up=True);go("Daily");require(root,"Goal met")
        go("Next sleep day");require(root,"Sleep Duration · 7h 20m")
        root=scroll_until(root,"Manual Log");require(root,"Source: Wearable (Demo)");require(root,"Daily total only; sleep start and end times were not shared")
        manual=next(n for n in root.iter("node") if n.get("content-desc")=="Manual Log" and n.get("clickable")=="true")
        goal_button=next(n for n in root.iter("node") if n.get("content-desc")=="Sleep Goal" and n.get("clickable")=="true")
        mb=tuple(map(int,re.findall(r"\d+",manual.get("bounds"))));gb=tuple(map(int,re.findall(r"\d+",goal_button.get("bounds"))))
        assert mb[2]<=gb[0] and mb[1]<gb[3] and gb[1]<mb[3],"Sleep actions must share one row"
        assert abs((mb[2]-mb[0])-(gb[2]-gb[0]))<=2,"Sleep actions must have equal widths"
        assert not any(n.get("text")=="Saved Sleep Logs" for n in root.iter("node")),"Removed daily sleep logs card remains"
        root=scroll_until(root,"Manual Log",up=True)
        go("Manual Log");capture("sleep-log-entry","Hours");require(root,"Save entry")
        require(root,"Sleep entry date ·");require(root,"Sleep duration (hours)");back()
        go("Home");go("Daily timeline");capture("timeline","Timeline")
        assert not any(n.get("clickable")=="true" and n.get("content-desc") in ("All","Activity","Nutrition","Hydration","Sleep") for n in root.iter("node")), "Retired Timeline category pills remain"
        # Traverse the actual unfiltered list. All independent canonical demo
        # observations must remain, including three separate water logs and all
        # four imported meals. Reference-only duplicate overlays are not events.
        summary=require(root,"Day Summary, view trends")
        date_control=require(root,"Select timeline date,")
        assert int(re.findall(r"\d+",summary.get("bounds"))[1])<int(re.findall(r"\d+",date_control.get("bounds"))[1]),"Day Summary is not above date selector"
        assert sum(n.get("content-desc")=="Day Summary, view trends" for n in root.iter("node"))==1
        assert "Goal met" in (require(root,"Steps, 8,420").get("content-desc") or "")
        observed=set()
        previous_signature=None
        for _ in range(12):
            observed.update(((n.get("content-desc") or "")+" "+(n.get("text") or "")).strip() for n in root.iter("node"))
            signature=tuple((n.get("text"),n.get("content-desc"),n.get("bounds")) for n in root.iter("node"))
            if signature==previous_signature:break
            previous_signature=signature
            shell("input swipe 510 1770 510 530 390");root=wait_ui()
        actual_events=("6:30 AM, Weight, Sample HB-411","7:30 AM, Breakfast","7:45 AM, Strength training",
                       "8:15 AM, Water, Manual entry","11:10 AM, Water, Manual entry","12:20 PM, Lunch",
                       "2:14 PM, Water, Manual entry","3:45 PM, Snack","7:10 PM, Dinner")
        for event in actual_events:
            assert any(event in v for v in observed), "Independent Timeline record missing: "+event
        for overlay in ("7:30 AM, Weight, Manual entry","8:00 AM, Breakfast, Manual entry","10:45 PM, Sleep"):
            assert not any(overlay in v for v in observed), "Reference-only duplicate overlay remains: "+overlay
        assert not any("Source filter" in v or "View day" in v or "Recorded events only" in v for v in observed),"Duplicate Timeline info panel remains"
        root=scroll_until(root,"Dinner",up=True,attempts=12);capture("timeline-all-records","Dinner")
        root=scroll_until(root,"Day Summary, view trends",up=True,attempts=12)
        root=scroll_until(root,"Wearable (Demo)");require(root,"daily total, not an event time")
        root=scroll_until(root,"Day Summary, view trends",up=True)
        go("Day Summary, view trends");capture("timeline-day-summary","Steps trend");require(root,"8,420 steps")
        go("7D");root=scroll_until(root,"7 of 7 days recorded")
        root=scroll_until(root,"Select day summary metric, Steps",up=True)
        assert any(n.get("content-desc")=="Home" and n.get("selected")=="true" for n in root.iter("node")), "Home must remain selected before the day-summary picker"
        go("Select day summary metric, Steps");capture("timeline-metric-dropdown","Select metric")
        density=int(re.findall(r"\d+",read_shell("wm density"))[-1])/160
        for label in ("Steps","Calories"):
            node=next(n for n in root.iter("node") if n.get("text")==label)
            x1,y1,x2,y2=map(int,re.findall(r"\d+",node.get("bounds")))
            assert y2-y1>=round(48*density)-1, "Choice row is smaller than 48dp: "+label
            if node.get("checkable")=="true":
                assert node.get("checked")==("true" if label=="Steps" else "false"),"Choice state changed: "+label
        go("Calories")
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
        root=scroll_until(root,"Day Summary, view trends",up=True)
        assert "Below goal" in (require(root,"Steps, 7,518").get("content-desc") or "")
        go("Day Summary, view trends")
        capture("timeline-previous-day-summary","7,518 steps");require(root,previous_label)
        go("Select day summary metric, Steps");go("Water intake (L)");require(root,"Water intake (L) trend");require(root,"2.0 L");require(root,previous_label)
        go("90D");assert any(n.get("text")=="90D" and n.get("selected")=="true" for n in root.iter("node"))
        go("1Y");assert any(n.get("text")=="1Y" and n.get("selected")=="true" for n in root.iter("node"))
        go("30D");assert any(n.get("text")=="30D" and n.get("selected")=="true" for n in root.iter("node"))
        back();root=scroll_until(root,"Next day",up=True);go("Next day")
        require(root,f"{DEMO_DATE.strftime('%a')}, {DEMO_DATE.day} {DEMO_DATE.strftime('%b %Y')}")
    if contains_section("workout-library"):
        root=workout_library(root,theme)
    if contains_section("workout-session"):
        root=workout_session_flow(root,theme)
    if contains_section("workout-persistence"):
        root=workout_persistence_flow(root,theme,reuse_fixture=section=="full")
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
    for label,expected in (("Steps,","no configured goal"),("Protein,","no configured goal"),("Weight,","measurement logging streak: 0 days"),("Calories,","days with meals logged: 0 days"),("Sleep,","goal streak: 0 days"),("Water,","no configured goal")):
        root=scroll_until(root,label)
        desc=require(root,label).get("content-desc","")
        assert expected in desc, (label,desc)
        assert "No data" not in desc, "Dashboard must not expose source placeholders: "+desc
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

def settle_demo_home(root):
    # Start demo recreates MainActivity. Require two consecutive fresh actual
    # demo Home hierarchies before sending another navigation tap.
    for _ in range(8):
        if visible_match(root,"Exit demo") is not None and visible_match(root,"Daily habit consistency") is not None:
            settled=wait_ui()
            if visible_match(settled,"Exit demo") is not None and visible_match(settled,"Daily habit consistency") is not None:
                return settled
            root=settled
        else:
            root=wait_ui()
    raise AssertionError("Demo task restart did not settle on Home")


def enter_demo(root):
    root=choose(choose(root,"Profile"),"Settings")
    return settle_demo_home(choose(root,"Start demo"))

def assert_demo_home_profile(root,theme):
    shot("home-"+theme,root);require(root,"Daily habit consistency")
    nav_labels=("Home","Habits","Quick add","Measure","Profile")
    nav_nodes=[n for n in root.iter("node") if n.get("content-desc") in nav_labels and n.get("clickable")=="true"]
    nav_order=tuple(n.get("content-desc") for n in sorted(nav_nodes,key=lambda n:int(re.findall(r"\d+",n.get("bounds"))[0])))
    assert nav_order==nav_labels, f"Unexpected dock order: {nav_order}"
    assert_header_visual_balance(root)
    root=choose(root,"Open profile");require(root,"My Profile");require(root,"FitTrack User")
    assert_shared_profile_header(root)
    root=choose(root,"Home");require(root,"Daily habit consistency")
    root=choose(root,"Measure");require(root,"Saved measurement · 89.60 kg")
    assert_shared_profile_header(root,True)
    root=choose(root,"Open profile");require(root,"My Profile")
    shell("input keyevent BACK");root=wait_ui();require(root,"Saved measurement · 89.60 kg")
    root=choose(root,"Home");require(root,"Daily habit consistency")
    # Verify all six dashboard tiles in order, including the actual demo data and trend.
    for label in ("Steps, 8,420","Protein, 102","Weight, 89.6 kg","Calories, 920","Sleep, 7h 20m","Water, 1.5"):
        root=scroll_until(root,label)
        node=require(root,label)
        assert (node.get("content-desc") or "").startswith(label), "Dashboard metric card missing: "+label
        for source_label in ("Sample data","Sample scale","Sample Samsung Health","Sample watch","Demo meals","Health Connect","Manual","HB-411","SnapCalorie"):
            assert source_label.casefold() not in (node.get("content-desc") or "").casefold(), "Dashboard card must not expose source: "+label
            assert all((child.get("text") or "").casefold()!=source_label.casefold() for child in node.iter("node")), "Dashboard card shows source: "+label
        if label.startswith("Weight,"):
            assert "-0.4%" in node.get("content-desc",""), "Expected actual sample weight percentage"
        expected={
            "Steps":"goal streak: 1 day, includes today",
            "Protein":"goal streak: 1 day, today not counted yet",
            "Weight":"measurement logging streak: 91 days, includes today",
            "Calories":"days with meals logged: 8 days, includes today",
            "Sleep":"goal streak: 1 day, today not counted yet",
            "Water":"goal streak: 1 day, today not counted yet",
        }[label.split(",")[0]]
        assert expected in node.get("content-desc",""), (label,expected,node.get("content-desc",""))
        if label.startswith("Calories,"):
            assert "Logged: 46% of budget" in node.get("content-desc",""), "Expected neutral budget comparison"
            assert "goal streak" not in node.get("content-desc","")
    root=scroll_until(root,"7h 20m",up=True);require(root,"7h 20m")
    root=scroll_until(root,"Today's habits");require(root,"Today's habits")
    root=scroll_until(root,"See all habits");require(root,"See all habits")
    assert not any((n.get("content-desc") or "").startswith("Completed ") for n in root.iter("node")), "Completed habits must not appear on Home"
    root=choose(root,"See all habits");require(root,"Daily Completion");require(root,"4/5")
    assert any(n.get("content-desc")=="Habits" and n.get("selected")=="true" for n in root.iter("node")), "Habits dock tab not selected"
    root=choose(root,"Home");require(root,"Daily habit consistency")
    root=choose(root,"Habits");require(root,"Daily Completion")
    assert_shared_profile_header(root,True)
    root=choose(root,"Open profile");shot("profile-"+theme,root);require(root,"FitTrack User")
    # Profile destinations are full-width rows in reading order, without grid holes.
    row_bounds=[]
    for group,labels in (
        ("Body & measurements",("3D body view, Visualize shape","Body measurements, Log circumferences")),
        ("Data & reports",("Devices & data sync, Sources & permissions","Reports, Trends & summaries","Data export & backup, Private local records")),
        ("Preferences",("Reminders, Local daily alerts","Settings, Privacy & more"))
    ):
        root=scroll_until(root,group);require(root,group)
        for label in labels:
            root=assert_card_target(root,label)
            node=next(n for n in root.iter("node") if n.get("content-desc")==label and n.get("clickable")=="true")
            x1,y1,x2,y2=map(int,re.findall(r"\d+",node.get("bounds")))
            row_bounds.append((x1,x2))
    assert max(x1 for x1,_ in row_bounds)-min(x1 for x1,_ in row_bounds)<=2
    assert max(x2 for _,x2 in row_bounds)-min(x2 for _,x2 in row_bounds)<=2
    screen_width=int(re.findall(r"\d+x\d+",read_shell("wm size"))[-1].split("x")[0])
    assert all(x2-x1>=.75*screen_width for x1,x2 in row_bounds),"Profile destinations are not full-width list rows"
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
        root=choose(root,"Dark");root=settle_demo_home(choose(root,"Start demo"))
    else:
        root=enter_demo(root)
        root=choose(root,"Profile");require(root,"My Profile")
        root=choose(root,"Settings")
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
    if section=="workout-persistence":
        root=workout_isolation(root,theme)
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
        tap_node(tile);root=wait_ui();require(root,"Steps total · No recorded steps")
        assert not any("8,420 steps" in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node")), "Demo steps leaked into real session"
        require(root,"Calories, No walking calorie estimate")
        assert not any("269 kcal" in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node")), "Demo walking estimate leaked into real session"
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
    root=save_legacy_workout(root);shot("baseline-49-workout-before-upgrade",root)
    root,expected=import_history_fixture(root)
    # No uninstall or data clear: both independent record stores must survive the upgrade.
    shell("am force-stop "+PACKAGE)
    install_candidate(apk,version)
    root=start();root=open_manual_entries(root);root=scroll_until(root,"0.75 L")
    require(root,"0.75 L")
    assert sum(n.get("text")=="0.75 L" for n in root.iter("node"))==1,"Upgrade duplicated the baseline water record"
    shot("personal-before",root)
    root=assert_legacy_workout(root);shot("workout-legacy-after-upgrade",root)
    # A newly saved weight-only observation must not silently promote values
    # from the older full composition fixture into the current Measure grid.
    root=choose(root,"Measure");root=scroll_until(root,"Saved measurement · 83.25 kg",up=True)
    require(root,"Saved measurement · 83.25 kg")
    root=scroll_until(root,"Weight saved · body composition unavailable")
    require(root,"Weight saved · body composition unavailable")
    for unavailable in ("BMI, not recorded","BFR, not recorded","Body Water, not recorded"):
        root=scroll_until(root,unavailable)
        require(root,unavailable)
    root=open_history(root);require(root,"83.25 kg");shot("history-real-before-demo",root)
    print("Signed upgrade preserved original water and scale history",flush=True)

    root=enter_demo(root)
    root=choose(choose(root,"Quick add"),"Workout Stats")
    root=scroll_until(root,"Session details")
    assert not any("Legacy QA Workout" in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
    shot("workout-legacy-demo-isolated",root)
    root=save_water(root,"0.65",unit="mL");require(root,"0.65 L");shot("water-saved-dark",root)
    assert sum(n.get("text")=="0.65 L" for n in root.iter("node"))==1,"New demo water entry missing or duplicated"
    assert not any(n.get("text")=="0.75 L" for n in root.iter("node")),"Actual water mixed into demo"
    # Verify the other unit and the chosen past date through the real log UI.
    root=choose(choose(root,"Quick add"),"Water")
    root=choose(root,"Previous water day");require(root,"Daily intake · 2.0 L")
    root=choose(root,"Log custom water amount");root=choose(root,"Water unit");root=choose(root,"L")
    tap(root,"Water amount");shell("input text 0.5")
    if "mInputShown=true" in read_shell("dumpsys input_method"):shell("input keyevent BACK")
    root=wait_ui();root=choose(root,"Save entry")
    require(root,"Choose water date · Wed, 22 Jan 2025")
    root=scroll_until(root,"Water entry · 22 Jan")
    require(root,"500 mL")
    root=scroll_until(root,"Next water day",up=True);root=choose(root,"Next water day")
    require(root,"Today's Intake · 2.15 L")
    root=open_history(root);require(root,"Sample weight measurements")
    root=assert_history_controls(root,demo=True);require(root,"89.60 kg")
    assert not any(n.get("text") in ("83.25 kg","83.75 kg") for n in root.iter("node"))
    shot("history-demo-isolated-dark",root)
    root=choose(root,"Exit demo");root=open_manual_entries(root)
    root=scroll_until(root,"0.75 L");require(root,"0.75 L");shot("personal-after",root)
    assert not any("0.65 L" in n.get("text","") for n in root.iter("node"))
    root=assert_legacy_workout(root);shot("workout-legacy-after-demo",root)
    root=open_history(root);require(root,"83.25 kg")
    root=assert_history_controls(root,demo=False);shot("history-real-after-demo",root)
    export_history_fixture(root,expected)
    print("Signed upgrade and demo isolation passed: exact history export and original water preserved.",flush=True)

SCREENSHOT_GROUPS={
    "measure": ("measure","measure-saved","measure-actions","measure-grid","measure-body-composition","measure-visceral-trend",
                "measure-weight-7-days","measure-weight-7-days-coverage",
                "measure-previous-point","measure-first-point","measure-body-metrics","measure-inline-demo","measure-inline-restored","history"),
    "body": ("body","body-dragged","body-hit","body-edit-preview","body-tape-history",
             "body-metrics","body-reference-labels-front","body-reference-labels-back","zoom","side","rear","reference","regions","selected","tape"),
    "quick": ("quick","meal-import","writers","meal","meal-saved","water","water-monthly","water-entries","water-entry","workout","workout-goal","workout-past","workout-monthly","workout-entry","sleep-entry","manual-weight","manual-weight-saved"),
    "habits": ("habits","habits-header-scrolled","habits-list","habit-new","habit-icon-preset","habits-week","habits-month","habit-detail","habit-detail-header-scrolled","habit-range",
               "habit-selected-day","habit-colors","habit-edit","habit-water-past","habit-detail-reference","habit-quantitative-sync","habit-report-quantity",
               "home-habit-pending","habit-missed-history","home-habit-missed-hidden"),
    "analytics": ("analytics","manual-chart","steps-history","steps-source-info","steps-metric-toggle","steps-history-calendar","calories-history","reports","weekly","weekly-habits","monthly-report","monthly-habits","report-exports",
                  "goals","goals-targets","target","goals-workout-target","goals-workout-shared"),
    "profile": ("display-name","scale-profile","profile-saved","settings","ai-share-range","ai-share-preview","privacy","advanced"),
    "sync": ("manual-sync-demo-isolated","reminders","reminders-water","reminders-workout","reminders-add","reminders-time-picker","reminders-preview-saved","reminders-custom","sync","sync-diagnostics","nutrition",
             "nutrition-protein-goal","nutrition-monthly","nutrition-monthly-day",
             "nutrition-daily-nutrients","nutrition-meal-detail","nutrition-meal-detail-reference"),
    "home": ("home","profile","sleep","sleep-goal-editor","sleep-monthly","sleep-history","sleep-log-entry","timeline","timeline-all-records","timeline-day-summary","timeline-metric-dropdown","timeline-previous-day-summary"),
    "workout-library": ("workout-planner-home","workout-planner-library",
                *("workout-guide-"+item[1] for item in WORKOUT_DEMOS),
                "workout-guide-fullscreen-library","workout-guide-fullscreen-fit-library","workout-guide-fullscreen-reset-library"),
    "workout-session": ("workout-guide-fullscreen-active","workout-guide-fullscreen-fit-active","workout-guide-fullscreen-reset-active","workout-nav-single","workout-nav-first","workout-nav-middle","workout-nav-last","workout-planner-paused-timers",
                "workout-planner-builder","workout-planner-active","workout-planner-session",
                "workout-planner-history","workout-planner-history-empty-date","workout-planner-selected-routine","workout-planner-exercise-timer"),
    "workout-persistence": ("workout-planner-after-routine-delete","workout-planner-reindexed-sets","workout-planner-previous","workout-planner-resumed","workout-planner-paused-after-restart"),
}
UPGRADE_SCREENSHOTS={"baseline-49-home-empty-dark","baseline-49-water-before-upgrade",
 "baseline-49-history-before-upgrade","baseline-49-workout-before-upgrade","workout-legacy-after-upgrade","workout-legacy-demo-isolated","workout-legacy-after-demo","personal-before","history-real-before-demo",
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
            names.update(("body-current-after-tape-dark","body-previous-dark","body-private-waist-legend-dark"))
            names.update("body-seam-"+region+"-"+orientation+"-dark"
                         for orientation,regions in (("front",("chest","shoulders","upper-arm","thigh","calf","waist")),
                                                     ("back",("back","shoulders","upper-arm","thigh","calf")))
                         for region in regions)
        if "home" in sections:
            names.update(("quick-small","quick-motion-dark"))
    if suite=="light" and "profile" in sections:
        names.update(("settings-light-before-reinstall","settings-light-after-reinstall"))
    if section=="workout-persistence":
        names.add("workout-planner-real-empty-"+suite)
        if suite=="dark":names.update(("workout-planner-real-saved-dark","workout-planner-demo-isolated-dark","workout-planner-real-after-demo-dark"))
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
