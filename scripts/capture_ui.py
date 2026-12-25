#!/usr/bin/env python3
"""Run against a disposable DEBUG emulator only. Fixtures are never bundled in the app."""
import datetime as dt
import json
import pathlib
import re
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.fittrack.healthbridge"
OUT = pathlib.Path("ui-screenshots")
OUT.mkdir(exist_ok=True)
def adb(*args, **kw):
    return subprocess.run(["adb", *args], check=True, **kw)
def shell(command):
    return adb("shell", command, text=True, stdout=subprocess.PIPE).stdout
def pref(name, values):
    root=ET.Element("map")
    for k,v in values.items():
        if isinstance(v, int):
            ET.SubElement(root,"long" if abs(v)>2147483647 else "int",{"name":k,"value":str(v)})
        else:
            ET.SubElement(root,"string",{"name":k}).text=str(v)
    with tempfile.NamedTemporaryFile(suffix=".xml") as f:
        ET.ElementTree(root).write(f.name,encoding="utf-8",xml_declaration=True)
        remote="/data/local/tmp/"+name+".xml"
        adb("push",f.name,remote,stdout=subprocess.DEVNULL)
        shell("chmod 644 "+remote)
        shell("run-as "+PACKAGE+" sh -c 'mkdir -p shared_prefs && cat "+remote+" > shared_prefs/"+name+".xml'")
        shell("rm "+remote)

def focused():
    return any("mCurrentFocus=" in line and PACKAGE+"/" in line
               for line in shell("dumpsys window").splitlines())

def wait_ui():
    for attempt in range(12):
        time.sleep(2)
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
    if not any(n.get("content-desc")==page and n.get("selected")=="true"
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
def seed():
    today=dt.date.today();day=today.isoformat();earlier=(today-dt.timedelta(days=20)).isoformat()
    stamp=int(time.time()*1000)
    pref("fittrack_appearance",{"theme_mode":"dark"})
    pref("fittrack_local_v3",{"name":"Alex Morgan","goal_steps":"10000","goal_protein":"130","sync_status":"Demo fixture"})
    pref("hb411_profile",{"age":22,"height":173,"sex":0})
    pref("hb411_history",{"records":f"{day} 06:30:00 | 90.0 kg | BMI 30.1 | Fat 35.0% | Muscle 31.8% | Water 54.2% | Protein 16.9%\n{earlier} 06:30:00 | 93.4 kg | BMI 31.2 | Fat 36.2%"})
    vals={"steps":10420,"calories":920,"protein":102,"sleepHours":7.333,"water":2.0}
    for key in list(vals): vals[key+"Source"]="Emulator sample";vals[key+"UpdatedAt"]=stamp
    pref("fittrack_sync",{"days":json.dumps({day:vals}),"last_attempt":stamp,"last_sync":stamp})
    items=[]
    cases=[("steps","10,000 steps","STEPS",10000),("protein","100 g protein","PROTEIN",100),("water","Drink water","MANUAL",1),("smoke","No smoking","MANUAL",1),("gym","Gym / workout","MANUAL",1)]
    for id,name,mode,target in cases:
        items.append({"id":id,"name":name,"mode":mode,"target":target,"created":earlier,"weekdays":[1,2,3,4,5,6,7]})
    logs={"smoke":{day:"COMPLETE",(today-dt.timedelta(days=1)).isoformat():"COMPLETE"},"water":{day:"COMPLETE"},"gym":{(today-dt.timedelta(days=1)).isoformat():"MISSED"}}
    pref("fittrack_habits",{"items":json.dumps(items),"logs":json.dumps(logs)})

if __name__ == "__main__":
    apk=next(pathlib.Path("apk-for-ui").rglob("app-debug.apk"))
    adb("install","-r",str(apk))
    # Screenshot dimensions roughly match a modern 393dp phone.
    shell("wm size 1080x2340");shell("wm density 440")
    shell("settings put system font_scale 1.0")
    shell("settings put global window_animation_scale 0")
    shell("settings put global transition_animation_scale 0")
    shell("settings put global animator_duration_scale 0")
    shell("cmd statusbar collapse");shell("wm dismiss-keyguard")
    shell("am force-stop "+PACKAGE);seed()
    root=start();shot("home-dark",root);require(root,"Daily habit consistency");require(root,"10,420");require(root,"7h 20m");require(root,"Today's habits")
    tap(root,"Profile");root=wait_ui();shot("profile-dark",root);require(root,"Alex Morgan");require(root,"My progress");require(root,"90.0 kg");require(root,"-3.4 kg")
    tap(root,"Home");root=wait_ui();require(root,"Daily habit consistency")
    tap(root,"Quick add");root=wait_ui();require(root,"Quick add");require(root,"Manual weight")
    tap(root,"Home");root=wait_ui();require(root,"Daily habit consistency")
    shell("am force-stop "+PACKAGE);pref("fittrack_appearance",{"theme_mode":"light"})
    root=start();shot("home-light",root);require(root,"Daily habit consistency")
    tap(root,"Profile");root=wait_ui();shot("profile-light",root);require(root,"Alex Morgan")
    shell("am force-stop "+PACKAGE);shell("pm clear "+PACKAGE);pref("fittrack_appearance",{"theme_mode":"dark"})
    root=start();shot("home-empty-dark",root);require(root,"No score")
    print("Visual smoke test passed: home and profile in both themes, navigation and empty-data state.")
