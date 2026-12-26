#!/usr/bin/env python3
"""No-network cloud settings smoke checks on a fresh disposable emulator.

Run after installing a candidate built with/without local cloud configuration.
No test accounts or private records, no uploads, and no destructive app reset.
"""
import argparse
import capture_ui as ui


def exact(root,label):
    return any(label in (n.get("text"),n.get("content-desc")) for n in root.iter("node"))


def data_sync(root):
    root=ui.choose(root,"Profile")
    return ui.choose(root,"Devices & data sync")


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--configured",action="store_true",help="Candidate includes public project configuration")
    args=parser.parse_args()
    serial=ui.adb("get-serialno",text=True,stdout=ui.subprocess.PIPE).stdout.strip()
    assert serial.startswith("emulator-") and ui.shell("getprop ro.kernel.qemu").strip()=="1", "Use a disposable emulator only"
    root=ui.start()
    ui.require(root,"No score")
    assert not exact(root,"Exit demo"),"Start from local, non-demo mode"
    root=data_sync(root)
    root=ui.choose(root,"Cloud sync")
    ui.require(root,"Cloud sync")
    if args.configured:
        root=ui.scroll_until(root,"Not connected")
        ui.require(root,"Account email")
        ui.require(root,"Account password")
        root=ui.choose(root,"Sign in") # Blank fields are rejected before preview or network requests.
        ui.require(root,"Enter a valid email address")
        assert not exact(root,"Enable cloud sync")
    else:
        ui.require(root,"Not configured")
        ui.require(root,"saved records remain on this phone")
        assert not exact(root,"Sign in") and not exact(root,"Sync now")
    root=ui.choose(root,"Close")
    root=ui.enter_demo(root)
    ui.require(root,"Exit demo")
    root=data_sync(root)
    root=ui.scroll_until(root,"Data sources")
    assert not exact(root,"Cloud sync"),"Cloud sync must not appear in demo mode"
    root=ui.choose(root,"Exit demo")
    ui.require(root,"No score")
    print("Cloud settings smoke checks passed; no authentication or uploads performed")


if __name__=="__main__":
    main()
