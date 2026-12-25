#!/usr/bin/env python3
"""Drives the DimensionForge bridge end to end.

Phone:   adb forward tcp:8765 tcp:8765 && python3 scripts/smoke_test.py --token TOKEN
Desktop: ./gradlew :core:run   then   python3 scripts/smoke_test.py --token dev-token --headless
"""
import argparse, base64, json, pathlib, sys, time, urllib.error, urllib.request

ap = argparse.ArgumentParser()
ap.add_argument("--token", required=True)
ap.add_argument("--url", default="http://127.0.0.1:8765")
ap.add_argument("--scene", default=str(pathlib.Path(__file__).parent.parent / "scenes" / "EP01_S01_test.json"))
ap.add_argument("--headless", action="store_true", help="skip commands that need a GPU")
ap.add_argument("--render", action="store_true", help="also export the PNG sequence")
args = ap.parse_args()


def post(command, params=None, token=None):
    req = urllib.request.Request(
        args.url + "/command",
        data=json.dumps({"command": command, "params": params or {}}).encode(),
        headers={"X-DF-Token": token or args.token, "Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=120) as r:
        return json.load(r)


def check(command, params=None):
    reply = post(command, params)
    if not reply.get("ok"):
        sys.exit(f"FAIL {command}: {reply.get('error')}")
    print("ok  ", command)
    return reply.get("result")


try:
    post("get_scene_state", token="wrong")
    sys.exit("FAIL: a wrong token was accepted")
except urllib.error.HTTPError as e:
    assert e.code == 401, e.code
    print("ok   wrong token rejected")

for step in json.loads(pathlib.Path(args.scene).read_text())["commands"]:
    check(step["command"], step.get("params"))

before = check("get_scene_state")["scene"]
assert len(before["objects"]) == 28, len(before["objects"])
check("delete_object", {"id": "lantern"})
check("undo")
assert "lantern" in check("get_scene_state")["scene"]["objects"]
check("redo")
check("undo")
check("save_scene", {"name": "EP01_S01_test"})
check("new_scene")
check("load_scene", {"name": "EP01_S01_test"})
assert check("get_scene_state")["scene"] == before, "scene changed across save/load"

if not args.headless:
    shot = check("capture_preview", {"frame": 24, "width": 960, "height": 540})
    png = base64.b64decode(shot["png_base64"])
    assert png.startswith(b"\x89PNG") and len(png) > 5000
    pathlib.Path("smoke_preview.png").write_bytes(png)
    print("     wrote smoke_preview.png")
    if args.render:
        job = check("render_sequence", {"width": 1280, "height": 720})
        while job["state"] == "running":
            time.sleep(2)
            job = post("get_render_status", {"job": job["job"]})["result"]
            print(f"     {job['done']}/{job['total']}")
        assert job["state"] == "finished", job
        print("     frames in", job["location"])
print("SMOKE TEST PASSED")
