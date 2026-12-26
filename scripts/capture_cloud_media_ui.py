#!/usr/bin/env python3
"""Cloud-candidate signed UI validation. Never run on a personal device.

Separate from capture_ui.py so Build85 bundled-media assertions remain intact.
offline: pre-publication fallback, local logging, cache settings and cloud isolation.
published: requires explicit authorization of the immutable public media release;
           proves actual download, durable offline playback/zoom, clear and retry.
legacy-* : prewarm actual public media on each pristine emulator then execute the
           existing strict workout library/session/persistence assertions unchanged.

All workout records created here are synthetic demo/local emulator fixtures.
No authentication, account creation, sync approval or private data is performed.
"""
import argparse
import collections
import json
import re
import time
import zipfile
import capture_ui as ui

DEMO_PLAN = "QA Cloud Offline Bench"
REAL_PLAN = "QA Cloud Local Bench"
BENCH = ui.WORKOUT_DEMOS[0]
UNCACHED = ("Dumbbell Bench Press", "dumbbell-bench-press")
BLUEPRINT_FIXTURES=(
    ("Assisted Neutral-Grip Pull-Up","assisted-neutral-grip-pull-up",.005,.60),
    ("Arm Ergometer","arm-ergometer",.010,.55),
    ("45° Side Bend","45-side-bend",.005,.65),
    ("90/90 Hip Switch","90-90-hip-switch",.005,.60),
)



def exact_nodes(root, label):
    return [n for n in root.iter("node") if label in (n.get("text"), n.get("content-desc"))]


def raw_evidence(name, root, theme):
    """Native dialogs intentionally do not expose the shared app toolbar."""
    assert ui.focused(), "Unexpected overlay before cloud evidence"
    stem = "cloud-" + name + "-" + theme
    with open(ui.OUT / (stem + ".png"), "wb") as f:
        ui.adb("exec-out", "screencap", "-p", stdout=f)
    ui.ET.ElementTree(root).write(ui.OUT / (stem + ".xml"), encoding="utf-8")
    assert ui.focused(), "Unexpected overlay during cloud evidence"


def wait_seen(root, label, timeout=90):
    """Asynchronous network/cache state is observed, not assumed or mocked."""
    deadline = time.monotonic() + timeout
    attempt = 0
    while time.monotonic() < deadline:
        if ui.visible_match(root, label) is not None:
            return root
        # A visible status can be below the illustration. Never repeatedly
        # tap Retry, which would turn one request into multiple requests.
        if exact_nodes(root, label):
            try:return ui.scroll_until(root, label, attempts=4)
            except AssertionError:pass
        ui.page_swipe(root, up=(attempt % 6 >= 3))
        attempt += 1
        root = ui.wait_ui()
        time.sleep(.25)
    raise AssertionError("Timed out waiting for actual cloud UI state: " + label)


def online():
    ui.airplane_mode(False)
    for _ in range(30):
        state = ui.read_shell("dumpsys connectivity")
        active = re.search(r"(?mi)^\s*Active default network:\s*(\S+)", state)
        if active and active.group(1).lower() not in ("none", "null", "-1"):
            return
        time.sleep(.5)
    raise AssertionError("Disposable emulator never established a default network")


def preflight(apk):
    with zipfile.ZipFile(apk) as z:
        names = set(z.namelist())
        assert "assets/workout/media-release.json" in names, "Not a cloud-media candidate"
        assert not any(n.startswith("assets/workout/media/") and n.endswith(".webp") for n in names), "Bundled animation unexpectedly satisfies cloud test"
        thumbs = [n for n in names if n.startswith("assets/workout/thumbs/") and n.endswith(".webp")]
        assert len(thumbs) == 1157, "Full offline thumbnails missing"
        index=json.loads(z.read("assets/workout/media-release.json"))
        assert len(index["entries"])==1157 and len(index["packs"])>1
        assert index["releaseTag"]=="fittrack-workout-media-v1-"+index["derivativeManifestSha256"][:16]
        assert {n.removeprefix("assets/workout/thumbs/").removesuffix(".webp") for n in thumbs}==set(index["entries"])
        return index


def setup_demo(root, theme):
    root = ui.enter_demo(root)
    root = ui.choose(ui.choose(root, "Profile"), "Settings")
    root = ui.choose(root, "Dark" if theme == "dark" else "Light")
    return ui.choose(root, "Home")


def library(root):
    root = ui.open_workout_planner(root)
    root = ui.choose(root, "Exercise library")
    ui.require(root, "1,157 exercises · Offline catalog")
    return root


def search_exercise(root, name):
    # Android's input text shell accepts safe ASCII only. Search by a
    # distinctive ASCII phrase for titles with punctuation, but still select
    # and check the complete, exact accessible catalog title.
    aliases = {"45° Side Bend": "Side Bend", "90/90 Hip Switch": "Hip Switch"}
    if name not in aliases:
        return ui.workout_search(root, name)
    root = ui.replace_field(root, "Search exercises", aliases[name])
    root = ui.close_input()
    root = ui.scroll_until(root, "Exercise details: " + name)
    ui.exact_control(root, "Exercise details: " + name, require_clickable=True)
    assert not any(n.get("text") == "Catalog credits" or n.get("content-desc") == "Catalog credits"
                   for n in root.iter("node"))
    return root


def open_exercise(root, name):
    root = search_exercise(root, name)
    return ui.choose(root, "Exercise details: " + name)


def fallback(root, exercise_id, theme, evidence, retry=False):
    root = wait_seen(root, "Animation unavailable offline")
    ui.require(root, "Animation unavailable offline")
    root = ui.scroll_until(root, "Retry animation")
    ui.exact_control(root, "Retry animation", require_clickable=True)
    if retry:
        root = ui.choose(root, "Retry animation")
        root = wait_seen(root, "Animation unavailable offline")
        root = ui.scroll_until(root, "Retry animation")
        ui.exact_control(root, "Retry animation", require_clickable=True)
    # The fallback is a genuine visible static thumbnail, not a blank card,
    # fake animation label, or a play button that opens an unavailable decoder.
    label = "Exercise thumbnail · " + exercise_id
    root = ui.scroll_until(root, label, up=True)
    root, bounds = ui.full_animation_image(root, label)
    thumb=ui.exact_control(root,label)
    assert thumb.get("clickable")!="true", "Unavailable thumbnail opens an animation/zoom action"
    pixels = ui.animation_pixels(bounds)
    samples = collections.Counter(pixels[i:i+4] for i in range(0, len(pixels), 64))
    assert len(samples) > 12 and max(samples.values()) < sum(samples.values())*.99, "Thumbnail blank or almost entirely solid"
    ui.assert_guide_motion(bounds, exercise_id+" thumbnail", False)
    assert not exact_nodes(root, "Exercise animation · "+exercise_id)
    assert not exact_nodes(root, "Pause animation") and not exact_nodes(root, "Play animation")
    raw_evidence(evidence, root, theme)
    return root


def cache_usage(root, target=None, empty=None):
    deadline = time.monotonic()+30
    while time.monotonic()<deadline:
        hits = [re.fullmatch(r"([0-9]+\.[0-9]) MB used · (100|150|200) MB limit", n.get("text") or "") for n in root.iter("node")]
        hits = [m for m in hits if m is not None]
        if len(hits)==1:
            size, limit = float(hits[0].group(1)), int(hits[0].group(2))
            if (target is None or limit==target) and (empty is None or ((size==0)==empty)):
                assert 0<=size<=limit
                return root, size, limit
        root=ui.wait_ui()
        time.sleep(.2)
    raise AssertionError("Cache usage/limit did not reach expected state")


def cache_dialog(root):
    root=ui.scroll_to_control(root, "Animation cache", up=True)
    root=ui.choose(root, "Animation cache")
    ui.require(root, "Animation cache")
    return root


def exercise_cache(root, theme, require_nonempty=False, clear=True):
    root=cache_dialog(root)
    root, initial, initial_limit=cache_usage(root, empty=False if require_nonempty else True)
    assert initial_limit==100,"Default/persisted animation-cache limit should be 100 MB"
    for limit in (200,150,100):
        root=ui.choose(root, "Set limit: "+str(limit)+" MB")
        root, _, _=cache_usage(root, target=limit)
    raw_evidence("cache-limit",root,theme)
    if clear:
        root=ui.choose(root, "Clear downloaded animations")
        ui.require(root, "Clear downloaded animations?")
        ui.require(root, "workout logs are kept")
        root=ui.native_button(root,"Cancel")
        root, remaining, _=cache_usage(root,target=100,empty=False if require_nonempty else True)
        assert remaining==initial, "Cancelled clear changed the media cache"
        root=ui.choose(root,"Clear downloaded animations")
        root=ui.native_button(root,"Clear")
        root, _, _=cache_usage(root,target=100,empty=True)
        raw_evidence("cache-cleared",root,theme)
    return ui.native_button(root,"Done")


def local_session(root, theme, name, minutes, weight):
    root=ui.open_workout_planner(root)
    root=ui.workout_create_routine(root,name)
    root=ui.choose(root,"Save routine")
    root=ui.choose(root,"Start workout")
    root=fallback(root,BENCH[1],theme,"active-thumbnail-"+str(weight))
    root=ui.workout_record_set(root,[("Weight (kg)",str(weight)),("Reps","7")])
    root=ui.scroll_until(root,"Completed sets: 1 of 3",up=True,attempts=12)
    ui.require(root,"Completed sets: 1 of 3")
    root=ui.workout_finish(root,str(minutes))
    ui.require(root,"COMPLETED WORKOUT");ui.require(root,f"{minutes}:00");ui.require(root,"Duration")
    root=ui.scroll_until(root,f"Set 1 · {weight} kg · 7 reps")
    raw_evidence("local-session-"+str(weight),root,theme)
    return ui.choose(root,"Done")


def check_session(root,name,weight,day):
    root=ui.open_workout_planner(root)
    root=ui.workout_session(root,name,date=day,duration="11:00" if name==DEMO_PLAN else "9:00",logged_sets=1)
    ui.require(root,"COMPLETED WORKOUT")
    root=ui.scroll_until(root,f"Set 1 · {weight} kg · 7 reps")
    ui.require(root,f"Set 1 · {weight} kg · 7 reps")
    return root


def cloud_settings(root,theme,configured):
    # Fresh isolated emulator: no account, no sync permission, no credentials.
    root=ui.choose(ui.choose(root,"Profile"),"Devices & data sync")
    root=ui.scroll_until(root,"Cloud sync")
    root=ui.choose(root,"Cloud sync")
    if configured:
        ui.require(root,"Not connected")
        ui.require(root,"Account email");ui.require(root,"Account password")
        root=ui.choose(root,"Sign in") # Deliberately empty, no auth or preview.
        ui.require(root,"Enter a valid email address")
        assert not exact_nodes(root,"Enable cloud sync")
        root=ui.close_input()
    else:
        ui.require(root,"Not configured")
        ui.require(root,"saved records remain on this phone")
        assert not exact_nodes(root,"Sign in") and not exact_nodes(root,"Sync now")
    raw_evidence("cloud-settings-no-auth",root,theme)
    return ui.native_button(root,"Close")


def demo_no_cloud(root,theme):
    root=ui.choose(ui.choose(root,"Profile"),"Devices & data sync")
    root=ui.scroll_until(root,"Data sources")
    assert not exact_nodes(root,"Cloud sync"),"Demo mode leaks Cloud sync entry"
    raw_evidence("demo-no-cloud",root,theme)
    return ui.choose(root,"Home")


def offline_flow(root,theme,configured):
    # Establish no-network before any guide opens. Real local fixture is
    # synthetic, and never leaves the disposable emulator.
    root=ui.choose(ui.choose(root,"Profile"),"Settings")
    root=ui.choose(root,"Dark" if theme=="dark" else "Light")
    root=ui.choose(root,"Home")
    ui.assert_header_visual_balance(root)
    # Fresh real-mode synthetic emulator, no network/health permissions/cloud
    # sign-in. Manual refresh must not request auth or permission consent.
    root=ui.choose(root,"Manual sync")
    observed_progress=False
    deadline=time.monotonic()+40
    while time.monotonic()<deadline:
        if exact_nodes(root,"Sync in progress"):
            observed_progress=True
            raw_evidence("manual-sync-in-progress",root,theme)
        if any(n.get("content-desc")=="Manual sync" and n.get("clickable")=="true" for n in root.iter("node")):break
        root=ui.wait_ui()
        time.sleep(.15)
    else:raise AssertionError("Manual sync did not return to idle")
    ui.require(root,"No score")
    assert not exact_nodes(root,"Sign in") and not exact_nodes(root,"Enable cloud sync") and not exact_nodes(root,"Account email"),"Manual refresh bypassed auth/opt-in"
    assert not exact_nodes(root,"Exit demo"),"Real sync changed demo namespace"
    ui.assert_header_visual_balance(root)
    raw_evidence("manual-sync-real-idle-no-auth",root,theme)
    print("Manual sync returned idle; progress observed:",observed_progress,"(fast no-data completion is allowed)",flush=True)
    root=cloud_settings(root,theme,configured)
    root=local_session(root,theme,REAL_PLAN,9,55)
    root=ui.enter_demo(ui.choose(root,"Home"))
    root=ui.choose(ui.choose(root,"Profile"),"Settings")
    root=ui.choose(root,"Dark" if theme=="dark" else "Light")
    root=demo_no_cloud(root,theme)
    root=library(root)
    root=open_exercise(root,BENCH[0])
    root=fallback(root,BENCH[1],theme,"uncached-offline-retry",retry=True)
    root=ui.choose(root,"Back")
    root=exercise_cache(root,theme)
    root=ui.choose(root,"Back")
    root=local_session(root,theme,DEMO_PLAN,11,42)
    root=library(root)
    root=exercise_cache(root,theme)
    # Cache limit and workout history survive a full process restart, not just
    # live UI state; real/demo workout records remain distinct.
    ui.shell("am force-stop "+ui.PACKAGE)
    root=library(ui.start())
    root=cache_dialog(root);root,_,_=cache_usage(root,target=100,empty=True)
    root=ui.native_button(root,"Done")
    root=check_session(root,DEMO_PLAN,42,ui.DEMO_DATE)
    assert not any(REAL_PLAN in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
    raw_evidence("demo-history-after-clear-restart",root,theme)
    root=ui.choose(root,"Home")
    root=ui.choose(root,"Exit demo")
    root=ui.open_workout_planner(root)
    ui.require(root,REAL_PLAN)
    assert not any(DEMO_PLAN in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
    root=ui.choose(root,"History")
    root=ui.scroll_until(root,"View session: "+REAL_PLAN)
    ui.require(root,"View session: "+REAL_PLAN)
    target=next(n for n in root.iter("node") if (n.get("content-desc") or "").startswith("View session: "+REAL_PLAN))
    ui.tap_node(target);root=ui.wait_ui()
    ui.require(root,"COMPLETED WORKOUT")
    root=ui.scroll_until(root,"Set 1 · 55 kg · 7 reps")
    assert not any(DEMO_PLAN in ((n.get("text") or "")+" "+(n.get("content-desc") or "")) for n in root.iter("node"))
    raw_evidence("real-history-after-demo-clear",root,theme)


def warm_media(root,theme,exercises=ui.WORKOUT_DEMOS):
    root=library(root)
    for name,exercise_id,gear in exercises:
        root=open_exercise(root,name)
        root=wait_seen(root,"Exercise animation · "+exercise_id)
        root=ui.scroll_until(root,"Exercise guide",up=True,attempts=12)
        root=ui.assert_animation(root,exercise_id,pause_resume=exercise_id==BENCH[1],verify_license=exercise_id==BENCH[1])
        root=ui.scroll_until(root,"Equipment ·")
        n=ui.require(root,"Equipment ·")
        assert gear.casefold() in ((n.get("text") or "")+" "+(n.get("content-desc") or "")).casefold()
        raw_evidence("downloaded-"+exercise_id,root,theme)
        root=ui.choose(root,"Back")
    root=cache_dialog(root);root,_,_=cache_usage(root,empty=False)
    root=ui.native_button(root,"Done")
    return ui.choose(root,"Back")


def blueprint_pixels(bounds, exercise, context):
    """Actual signed API33+ framebuffer of the known 512x384 source artwork.

    The independently audited 66 source frames have no output bright-neutral
    pixels and retain red/orange muscle colors and bright grey equipment.
    Accept bounded Android resampling (not zero noise at every pixel), prove
    stage-colored corners and preserved anatomical/equipment colors.
    """
    assert int(ui.read_shell("getprop ro.build.version.sdk").strip())>=33,"GPU blueprint requires API33+ signed emulator"
    _,exercise_id,min_red,min_stage=exercise
    x1,y1,x2,y2=bounds;w,h=x2-x1,y2-y1
    assert w>30 and h>30
    pixels=ui.animation_pixels(bounds)
    scale=min(w/512,h/384)
    iw,ih=round(512*scale),round(384*scale)
    left=(w-iw)//2;top=(h-ih)//2
    # Select the actual FIT_CENTER source rectangle (not letterbox or controls).
    # Ignore a one-pixel boundary raster ambiguity, never mask interior noise.
    rows=[pixels[(y*w+left+1)*4:(y*w+left+iw-1)*4] for y in range(top+1,top+ih-1)]
    rgb=bytes().join(rows);count=len(rgb)//4
    assert count>100
    stage=(26,36,48)
    def near_stage(r,g,b):return max(abs(r-stage[0]),abs(g-stage[1]),abs(b-stage[2]))<=5
    near=white=red=grey=0
    for r,g,b in zip(rgb[0::4],rgb[1::4],rgb[2::4]):
        low=min(r,g,b);chroma=max(r,g,b)-low
        near+=near_stage(r,g,b)
        white+=low>=230 and chroma<=15
        red+=chroma>=46 and r>g+10 and r>b+20
        grey+=95<=low<230 and chroma<50
    # Native 24x24 source corners were >96.5% stage in the audited frames;
    # allow Android scaling/edge antialiasing while disallowing a white box.
    window=max(2,round(24*scale));limit=0;total=0
    for cx,cy in ((left+1,top+1),(left+iw-window-1,top+1),
                  (left+1,top+ih-window-1),(left+iw-window-1,top+ih-window-1)):
        for y in range(cy,cy+window):
            for x in range(cx,cx+window):
                j=(y*w+x)*4;limit+=near_stage(*pixels[j:j+3]);total+=1
    if "thumbnail" not in context:
        # Full viewport letterbox/background is outside the shader input.
        # Actual near-corner view samples must stay dark even when the source
        # artwork does not cover them. This catches shading the stage itself.
        points=((2,2),(w-3,2),(2,h-3),(w-3,h-3))
        assert all(near_stage(*pixels[(y*w+x)*4:(y*w+x)*4+3]) for x,y in points),"Blueprint shader recolored the guide stage/letterbox"
    fractions=(near/count,white/count,red/count,grey/count,limit/total)
    print("Blueprint actual signed framebuffer",exercise_id,context,
          "stage/bright-neutral/red-orange/grey/corners",fractions,flush=True)
    assert fractions[0]>=min_stage,"Dark exercise artwork still has large non-stage background regions"
    assert fractions[1]<=.003,"Dark exercise retains excessive bright neutral/white noise"
    assert fractions[2]>=min_red,"Dark blueprint washed out red/orange muscle cue"
    assert fractions[3]>=.03,"Dark blueprint lost grey equipment/body outline contrast"
    assert fractions[4]>=.85,"Dark blueprint source corners retain a bright background box"


def blueprint_thumbnail(root,exercise,theme):
    name=exercise[0]
    root=search_exercise(root,name)
    n=ui.exact_control(root,"Exercise details: "+name,require_clickable=True)
    x1,y1,x2,y2=tuple(map(int,re.findall(r"\d+",n.get("bounds"))))
    density=int(re.findall(r"\d+",ui.read_shell("wm density"))[-1])/160
    # Library row: 65dp image before its accessible text column, 10dp margin,
    # both vertically centered. The decorative thumbnail itself is not a
    # second focus target and intentionally absent from accessibility tree.
    size=round(65*density);right=x1-round(10*density)
    top=(y1+y2-size)//2
    rect=(right-size,top,right,top+size)
    blueprint_pixels(rect,exercise,"library thumbnail")
    raw_evidence("blueprint-thumbnail-"+exercise[1],root,theme)
    return root


def blueprint_inline(root,exercise,theme,context):
    label="Exercise animation · "+exercise[1]
    root=wait_seen(root,label)
    root=ui.scroll_until(root,"Exercise guide",up=True,attempts=12)
    root=ui.assert_animation(root,exercise[1],pause_resume=True)
    root=ui.scroll_until(root,label,up=True)
    root,bounds=ui.full_animation_image(root,label)
    blueprint_pixels(bounds,exercise,context)
    raw_evidence("blueprint-"+context+"-"+exercise[1],root,theme)
    return root


def blueprint_warm(root,theme):
    root=library(root)
    for exercise in BLUEPRINT_FIXTURES:
        root=blueprint_thumbnail(root,exercise,theme)
        root=ui.choose(root,"Exercise details: "+exercise[0])
        root=blueprint_inline(root,exercise,theme,"online-inline")
        root=ui.choose(root,"Back")
    return ui.choose(root,"Back")


def blueprint_cached_and_active(root,theme):
    # All four actual representative public guides warmed online; no network
    # in this stage. Verify cached inline and real paused fullscreen same tone.
    for exercise in BLUEPRINT_FIXTURES:
        root=open_exercise(root,exercise[0])
        root=blueprint_inline(root,exercise,theme,"offline-inline")
        if exercise[1]=="assisted-neutral-grip-pull-up":
            def observe(tree,bounds,phase):
                blueprint_pixels(bounds,exercise,"library-fullscreen-"+phase)
                raw_evidence("blueprint-library-fullscreen-"+phase,tree,theme)
            root=ui.assert_fullscreen_zoom(root,exercise[1],theme,"blueprint-library",observe_fit=observe)
        root=ui.choose(root,"Back")
    root=ui.choose(root,"Back")
    # Enter the actual active workout/set tracker using the known opaque
    # source exercise; no direct cache/record injection, no network or auth.
    root=ui.open_workout_planner(root)
    root=ui.choose(root,"Create routine")
    root=ui.workout_value(root,"Routine name","QA Blueprint guide")
    root=ui.close_input()
    root=ui.workout_add_move(root,BLUEPRINT_FIXTURES[0][0])
    root=ui.choose(root,"Save routine");root=ui.choose(root,"Start workout")
    root=blueprint_inline(root,BLUEPRINT_FIXTURES[0],theme,"active-set-guide")
    def active_observe(tree,bounds,phase):
        blueprint_pixels(bounds,BLUEPRINT_FIXTURES[0],"active-fullscreen-"+phase)
        raw_evidence("blueprint-active-fullscreen-"+phase,tree,theme)
    root=ui.assert_fullscreen_zoom(root,BLUEPRINT_FIXTURES[0][1],theme,"blueprint-active",observe_fit=active_observe)
    root=ui.scroll_until(root,"Set tracker")
    root=ui.workout_record_set(root,[("Weight (kg)","20"),("Reps","8")])
    root=ui.scroll_until(root,"Completed sets: 1 of 3",up=True,attempts=12);ui.require(root,"Completed sets: 1 of 3")
    root=ui.assert_logged_workout_set(root,1,"20 kg · 8 reps")
    raw_evidence("blueprint-active-logged-set",root,theme)
    root=ui.workout_finish(root,"2.5");ui.require(root,"COMPLETED WORKOUT");ui.require(root,"2:30")
    root=ui.scroll_until(root,"Set 1 · 20 kg · 8 reps")
    raw_evidence("blueprint-active-completed-set",root,theme)
    root=ui.choose(root,"Done")
    root=library(root)
    return root


def published_flow(root,theme):
    root=setup_demo(root,theme)
    online()
    root=warm_media(root,theme)
    if theme=="dark":root=blueprint_warm(root,theme)
    ui.airplane_mode(True)
    ui.shell("am force-stop "+ui.PACKAGE)
    root=library(ui.start())
    # All five animations must decode and visibly move from persistent cache,
    # never a runtime network request, including actual full-screen zoom.
    for name,exercise_id,_ in ui.WORKOUT_DEMOS:
        root=open_exercise(root,name)
        root=wait_seen(root,"Exercise animation · "+exercise_id)
        root=ui.scroll_until(root,"Exercise guide",up=True,attempts=12)
        root=ui.assert_animation(root,exercise_id,pause_resume=exercise_id==BENCH[1])
        if exercise_id==BENCH[1]:
            root=ui.assert_fullscreen_zoom(root,exercise_id,theme,"cloud-cache",from_below=True)
        raw_evidence("offline-cached-"+exercise_id,root,theme)
        root=ui.choose(root,"Back")
    if theme=="dark":root=blueprint_cached_and_active(root,theme)
    root=open_exercise(root,UNCACHED[0])
    root=fallback(root,UNCACHED[1],theme,"uncached-with-cache",retry=True)
    root=ui.choose(root,"Back")
    # Clear genuinely populated durable cache; cancel must preserve byte usage.
    root=exercise_cache(root,theme,require_nonempty=True)
    root=open_exercise(root,BENCH[0])
    root=fallback(root,BENCH[1],theme,"previously-cached-cleared")
    root=ui.scroll_until(root,"Retry animation")
    online()
    root=ui.choose(root,"Retry animation")
    root=wait_seen(root,"Exercise animation · "+BENCH[1])
    root=ui.scroll_until(root,"Exercise guide",up=True,attempts=12)
    root=ui.assert_animation(root,BENCH[1],pause_resume=True)
    raw_evidence("retry-online-restores-animation",root,theme)
    if theme=="dark":
        root=ui.open_workout_planner(root)
        root=ui.workout_session(root,"QA Blueprint guide",date=ui.DEMO_DATE,duration="2:30",logged_sets=1)
        root=ui.scroll_until(root,"Set 1 · 20 kg · 8 reps")
        ui.require(root,"Set 1 · 20 kg · 8 reps")
        raw_evidence("blueprint-history-after-populated-cache-clear",root,theme)


def legacy_flow(root,theme,section):
    root=setup_demo(root,theme)
    online()
    root=warm_media(root,theme,ui.WORKOUT_DEMOS if section=="workout-library" else ((ui.WORKOUT_DEMOS[0],ui.WORKOUT_DEMOS[2],ui.WORKOUT_DEMOS[-1]) if section=="workout-session" else (ui.WORKOUT_DEMOS[0],ui.WORKOUT_DEMOS[-1])))
    # Exact existing routines, timers, history, upgrade and offline
    # animation assertions remain intact. Preload verified public bytes only.
    if section=="workout-library":
        root=ui.workout_library(root,theme)
    elif section=="workout-session":
        root=ui.workout_session_flow(root,theme)
    elif section=="workout-persistence":
        root=ui.workout_persistence_flow(root,theme)
        root=ui.workout_isolation(root,theme)
    else:raise AssertionError(section)
    ui.verify_screenshot_pairs(theme,section)


def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--theme",required=True,choices=("dark","light"))
    ap.add_argument("--mode",required=True,choices=("offline","published","legacy-workout-library","legacy-workout-session","legacy-workout-persistence"))
    ap.add_argument("--configured",action="store_true",help="Candidate contains public project config, but no test credentials are entered")
    ap.add_argument("--allow-published-media",action="store_true",help="Explicit release-owner authorization for real public media GETs")
    args=ap.parse_args()
    if args.mode!="offline" and not args.allow_published_media:
        ap.error("Published media validation is blocked until immutable public release is authorized")
    serial=ui.adb("get-serialno",text=True,stdout=ui.subprocess.PIPE).stdout.strip()
    assert serial.startswith("emulator-"),"Do not run on a personal device"
    apk,version=ui.candidate_input()
    preflight(apk)
    ui.configure_emulator()
    ui.install_candidate(apk,version)
    try:
        ui.airplane_mode(True)
        root=ui.start();ui.require(root,"No score")
        if args.mode=="offline":
            offline_flow(root,args.theme,args.configured)
            print("PASS: offline fallback/local logging/cache controls/cloud demo isolation; online media NOT verified",flush=True)
        elif args.mode=="published":
            published_flow(root,args.theme)
            print("PASS: actual authorized public media download, durable offline playback/zoom, clear and retry",flush=True)
        else:
            legacy_flow(root,args.theme,args.mode.removeprefix("legacy-"))
            print("PASS: original strict signed workout shard after actual media prewarm",flush=True)
        # All captured actual screenshots must retain matching hierarchy pairs.
        png={p.stem for p in ui.OUT.glob("*.png")}
        xml={p.stem for p in ui.OUT.glob("*.xml")}
        assert png and png==xml
    finally:
        if args.mode=="offline":ui.shell("am force-stop "+ui.PACKAGE)
        ui.airplane_mode(False)


if __name__=="__main__":
    main()
