#!/usr/bin/env python3
"""Three screens on a PC, placed from openHAB, with the image just started as in pc_start.sh and SCREENS=1 (its virtual screens cannot be unplugged again, so start it anew for every run): ./places_test.py <openHAB url> <file with admin token> <container> <mac> [folder for pictures]"""
import json, re, subprocess, sys, time, urllib.request
URL, KEY, BOX, MAC = sys.argv[1], open(sys.argv[2]).read().strip(), sys.argv[3], sys.argv[4]; OUT = sys.argv[5] if len(sys.argv) > 5 else None
ID = MAC.replace(":", ""); bad = 0
def api(method, path="", body=None):
    q = urllib.request.Request(URL + "/rest/thinclient" + path, method=method, data=None if body is None else json.dumps(body).encode(), headers={"Content-Type": "application/json", "Authorization": "Bearer " + KEY})
    with urllib.request.urlopen(q, timeout=25) as r: return json.loads(r.read())
def box(c): return subprocess.run(["docker", "exec", "-e", "DISPLAY=:0", BOX, "chroot", "/w/root", "sh", "-c", c], capture_output=True, text=True).stdout
me = lambda: next(c for c in api("GET")["clients"] if c["id"] == ID)
def check(name, ok, info=""):
    global bad
    bad += not ok; print("ok  " if ok else "FAIL", name, "" if ok else info, flush=True)
def until(f, s=25):
    end = time.time() + s
    while time.time() < end:
        if f(): return True
        time.sleep(0.4)
    return False
act = lambda what: api("POST", f"/clients/{ID}/action", {"action": what})
save = lambda **k: api("PUT", "/clients/" + ID, {"label": me()["label"], "config": k})
def real(): return {m[1]: (bool(m[2]), int(m[5]), int(m[6]), int(m[3]), int(m[4])) for m in re.finditer(r"^(\S+) connected (primary )?(\d+)x(\d+)\+(\d+)\+(\d+)", box("xrandr"), re.M)}
def win(name): m = re.search(r"Absolute upper-left X:\s+(-?\d+)\s+Absolute upper-left Y:\s+(-?\d+)[\s\S]*?Width: (\d+)\s+Height: (\d+)", box(f"xwininfo -name '{name}'")); return m and tuple(map(int, m.groups()))
def picture(n):
    if not OUT: return
    r = subprocess.run(["docker", "exec", "-e", "DISPLAY=:0", BOX, "chroot", "/w/root", "import", "-window", "root", "-resize", "30%", "png:-"], capture_output=True)
    if r.stdout: open(f"{OUT}/{n}.png", "wb").write(r.stdout)
    else: print("     no picture:", r.stderr.decode()[:200])
def place(*s): save(layout=json.dumps([{"id": i, "x": x, "y": y, "on": True, **(m[0] if m else {})} for i, x, y, *m in s]))
save(autoLogin=False, password="-", screenOffMinutes=0, sleepMinutes=0, layout="", screens="all")
box("for i in 1 2; do xrandr --addmode DUMMY$i 1920x1080; xrandr --output DUMMY$i --mode 1920x1080 --right-of DUMMY$((i-1)); done"); time.sleep(16)
box("pkill -f 'thinclient/[sw][ei]'; pkill xfreerdp3; true"); time.sleep(4)
check("three screens next to each other by themselves", until(lambda: real() == {"DUMMY0": (True, 0, 0, 1920, 1080), "DUMMY1": (False, 1920, 0, 1920, 1080), "DUMMY2": (False, 3840, 0, 1920, 1080)}), real())
check("openHAB knows them", until(lambda: [(m["n"], m["id"], m["x"], m["main"]) for m in me()["report"].get("monitors", [])] == [(1, "DUMMY0", 0, True), (2, "DUMMY1", 1920, False), (3, "DUMMY2", 3840, False)]), me()["report"].get("monitors"))
place(("DUMMY2", 0, 0, {"main": True}), ("DUMMY0", -1920, 100), ("DUMMY1", 1920, 0, {"mode": "1600x900"}))
want = {"DUMMY0": (False, 0, 100, 1920, 1080), "DUMMY1": (False, 3840, 0, 1600, 900), "DUMMY2": (True, 1920, 0, 1920, 1080)}
check("on the login screen a change is there at once", until(lambda: real() == want), real())
time.sleep(1.5); g = win("Thin client"); check("the login window is on the main screen, in the middle", g and 1920 <= g[0] and g[0] + g[2] <= 3840 and abs(g[0] + g[2] / 2 - 2880) < 20, g); picture("three-login")
time.sleep(1); box("xdotool type --delay 20 geheim1; xdotool key Return")
check("connected", until(lambda: me()["state"] == "connected", 30), me()["state"]); check("Windows lies over all three", until(lambda: win("thinclient-rdp") == (0, 0, 5440, 1180)), win("thinclient-rdp"))
act("numbers"); check("a number on every screen, also over Windows", until(lambda: box("pgrep -fc '[t]hinclient/window'").strip() == "3", 6)); time.sleep(1.2)
at = sorted((int(m[1]), int(m[2])) for i in re.findall(r"(0x[0-9a-f]+) \"Thin client\": \(\"[^\"]*\" \"Thinclient-number\"\)", box("xwininfo -root -tree")) for m in [re.search(r"X:\s+(-?\d+)\s+Absolute upper-left Y:\s+(-?\d+)", box("xwininfo -id " + i))])
check("each in the corner of its own screen", at == [(40, 140), (1960, 40), (3880, 40)], at); picture("three-numbers")
check("and gone by itself; still connected", until(lambda: box("pgrep -fc '[t]hinclient/window'").strip() == "0", 12) and me()["state"] == "connected")
pid = box("pgrep xfreerdp3"); place(("DUMMY0", 0, 0, {"main": True}), ("DUMMY2", 0, -1080), ("DUMMY1", 1920, 0)); time.sleep(4)
check("a change does not disturb who is working", box("pgrep xfreerdp3") == pid and real() == want); act("reconnect")
new = {"DUMMY0": (True, 0, 1080, 1920, 1080), "DUMMY1": (False, 1920, 1080, 1920, 1080), "DUMMY2": (False, 0, 0, 1920, 1080)}
check("after 'apply' one stands above the other", until(lambda: real() == new and box("pgrep xfreerdp3") not in ("", pid) and me()["state"] == "connected"), real()); check("and Windows again over all of it", until(lambda: win("thinclient-rdp") == (0, 0, 3840, 2160)), win("thinclient-rdp"))
order = box("xrandr --listactivemonitors"); check("the main one is named to FreeRDP", re.search(r"^ *\d+: \+\*?DUMMY0|^ *\d+: \+\*DUMMY0", order, re.M), order)
save(screens="first"); act("reconnect"); check("only the main screen", until(lambda: list(real()) == ["DUMMY0"] and me()["state"] == "connected"), real())
save(screens="all", layout=""); act("disconnect"); until(lambda: me()["state"] == "login")
three = {"DUMMY0": (True, 0, 0, 1920, 1080), "DUMMY1": (False, 1920, 0, 1920, 1080), "DUMMY2": (False, 3840, 0, 1920, 1080)}
check("all three again on the login screen", until(lambda: real() == three), real())
# this driver cannot turn a screen: then everything has to come on without that, and Windows too
place(("DUMMY0", 0, 0, {"main": True}), ("DUMMY1", 1920, 0, {"rotate": "left"}), ("DUMMY2", 3000, 0)); check("a wish the graphics card refuses: the screens stand all the same", until(lambda: real() == three), real())
place(("DUMMY1", 0, 0), ("DUMMY0", 1920, 100, {"main": True, "mode": "640x480"}), ("DUMMY2", 2560, 0)); check("a small main screen between two others", until(lambda: real() == {"DUMMY0": (True, 1920, 100, 640, 480), "DUMMY1": (False, 0, 0, 1920, 1080), "DUMMY2": (False, 2560, 0, 1920, 1080)}), real())
time.sleep(2.5); g = win("Thin client"); check("with the login window on it", g and 1920 <= g[0] and g[0] + g[2] <= 2560 and 100 <= g[1] < 580, g); picture("three-small"); save(layout=""); until(lambda: real() == three)
box("xrandr --addmode DUMMY3 1920x1080; xrandr --output DUMMY3 --mode 1920x1080 --pos 0x1500"); check("one switched on later joins on the login screen too", until(lambda: real() == {**three, "DUMMY3": (False, 5760, 0, 1920, 1080)}), real())
time.sleep(1); check("with a login window that works", bool(win("Thin client")) and me()["state"] == "login"); check("the session never crashed", "Traceback" not in box("true") and "Traceback" not in subprocess.run(["docker", "exec", BOX, "cat", "/w/pc-session.log"], capture_output=True, text=True).stdout)
print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
