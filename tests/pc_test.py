#!/usr/bin/env python3
"""Daily life of a thin client, with the image running as in pc_start.sh: ./pc_test.py <openHAB url> <file with admin token> <container> <mac>"""
import json, subprocess, sys, time, urllib.request
URL, KEY, BOX, MAC = sys.argv[1], open(sys.argv[2]).read().strip(), sys.argv[3], sys.argv[4]
ID = MAC.replace(":", ""); bad = 0
def api(method, path="", body=None):
    q = urllib.request.Request(URL + "/rest/thinclient" + path, method=method, data=None if body is None else json.dumps(body).encode(), headers={"Content-Type": "application/json", "Authorization": "Bearer " + KEY})
    with urllib.request.urlopen(q, timeout=25) as r: return json.loads(r.read())
def box(c): return subprocess.run(["docker", "exec", BOX, "chroot", "/w/root", "sh", "-c", c], capture_output=True, text=True).stdout
me = lambda: next(c for c in api("GET")["clients"] if c["id"] == ID)
def state(want, s=30):
    end = time.time() + s
    while time.time() < end:
        c = me()
        if (c["state"], c["detail"]) == want or want[1] is None and c["state"] == want[0]: return True
        time.sleep(0.25)
    print("     is:", (c["state"], c["detail"])); return False
def check(name, ok):
    global bad
    bad += not ok; print("ok  " if ok else "FAIL", name, flush=True)
def until(f, s=20):
    end = time.time() + s
    while time.time() < end:
        if f(): return True
        time.sleep(0.4)
    return False
act = lambda what: api("POST", f"/clients/{ID}/action", {"action": what})
save = lambda **k: api("PUT", "/clients/" + ID, {"label": me()["label"], "config": k})
def type_(password): time.sleep(1); box(f"DISPLAY=:0 xdotool type --delay 20 '{password}'; DISPLAY=:0 xdotool key Return")
rdp = lambda on: box("HOME=/tmp DISPLAY=:5 setsid freerdp-shadow-cli3 /port:3390 /sec:nla /sam-file:/tmp/sam /log-level:OFF >/dev/null 2>&1 & sleep 1" if on else "pkill freerdp-shadow")
if not box("pgrep freerdp-shadow"): rdp(True)
save(autoLogin=False, password="-", screenOffMinutes=0, sleepMinutes=0, loginAfterScreenOff=True); time.sleep(16)
box("pkill -f 'thinclient/[sw][ei]'; pkill xfreerdp3; true"); time.sleep(5)  # from the beginning, whatever an earlier run left behind
check("asks for the password", state(("login", None)))
type_("geheim1"); check("connected", state(("connected", "")))
pid = lambda: box("pgrep xfreerdp3").strip()
before = pid(); act("reconnect"); time.sleep(2); check("reconnect: comes back without asking again", state(("connected", ""))); check("and it is really a new connection", pid() and pid() != before)
rdp(False); check("Windows restarts: says so", state(("ready", "no-answer"), 90)); time.sleep(12); check("keeps trying", state(("ready", "no-answer"), 5))
old = pid(); rdp(True); check("connects by itself when Windows is back", state(("connected", ""), 40) and pid() not in ("", old))
act("disconnect"); check("after a disconnect it asks who sits there", state(("login", "ended")))
time.sleep(1); type_("geheim1"); state(("connected", "")); rdp(False); state(("ready", "no-answer"), 90); time.sleep(1); box("DISPLAY=:0 xdotool key Tab key space"); check("Windows gone: someone else may log in", state(("login", None))); rdp(True)
save(autoLogin=True, password="geheim1"); check("log in automatically: new settings work at once", state(("connected", "")))
save(password="fout"); time.sleep(3); check("a change does not disturb who is working", me()["state"] == "connected")
act("reconnect"); check("wrong saved password: asks", state(("login", "login-failed"))); time.sleep(15)
check("and is not tried again and again", state(("login", "login-failed"), 2))
save(password="geheim1"); check("corrected in openHAB: logs in by itself", state(("connected", "")))
save(password="fout"); time.sleep(17); act("reconnect"); state(("login", "login-failed")); time.sleep(1); type_("geheim1"); check("typing the right one works", state(("connected", "")))
r = api("POST", f"/clients/{ID}/command", {"command": "pgrep -c xfreerdp3; pgrep -u thin -fc '[t]hinclient/window'; ps -C xfreerdp3 -o args= | grep -c geheim1"})
check("one connection, no dialog left behind, no password in the process list", r["output"].split() == ["1", "0", "0"]); print("     ", r["output"].split())
save(autoLogin=False, screenOffMinutes=3); time.sleep(17); r = api("POST", f"/clients/{ID}/command", {"command": "cat /run/thinclient/settings.json; DISPLAY=:0 setxkbmap -query | grep layout"})
# whether the screen really goes off can only be seen on a real PC: a virtual screen cannot
check("screen timeout and keyboard reach the PC", "\"screenOffMinutes\": 3" in r["output"] and "be" in r["output"])
# another Windows PC, and nobody there (127.0.0.2 is the same test server under another address)
api("PUT", "/server", {"config": {"windowsPcs": "Eigen = 127.0.0.1:3390 jan; Tweede = 127.0.0.2:3390 jan"}})
save(autoLogin=False, password="-", screenOffMinutes=0, sleepMinutes=0); time.sleep(17); act("disconnect"); check("login screen with a choice", state(("login", "ended"))); time.sleep(1.5)
x = lambda *k: [box("DISPLAY=:0 xdotool " + c) or time.sleep(0.6) for c in k]
x("key shift+Tab", "key shift+Tab", "key space", "key Down", "key Return"); type_("geheim1")
check("connected to the other Windows PC, and openHAB knows it", state(("connected", "")) and until(lambda: me()["report"].get("windows") == "Tweede"))
save(screenOffMinutes=1); check("nobody there for a minute: login screen", state(("login", "idle"), 110)); check("and no connection left", not pid())
time.sleep(4); x("key shift"); type_("geheim1"); check("same Windows PC again after logging in", state(("connected", "")) and until(lambda: me()["report"].get("windows") == "Tweede"))
act("disconnect"); state(("login", "ended")); type_("geheim1"); check("the next one starts with this PC's own Windows PC", state(("connected", "")) and until(lambda: me()["report"].get("windows") == "Eigen"))
save(autoLogin=True, password="geheim1"); check("nobody there, logs in by itself: waits in the dark", state(("ready", ""), 110) and not pid()); time.sleep(12); check("and does not connect without anyone", me()["state"] == "ready" and not pid())
x("mousemove 300 300", "mousemove 310 310"); check("someone is back: straight into Windows", state(("connected", "")))
save(loginAfterScreenOff=False); time.sleep(85); check("without a new login the connection stays", me()["state"] == "connected")
box("""echo '{"adapter": "Intel", "on": true}' > /run/thinclient/bluetooth.json"""); api("POST", f"/clients/{ID}/action", {"action": "bluetooth", "text": "pair F0:F1:F2:F3:F4:01"})
check("a Bluetooth request reaches the PC", box("cat /run/thinclient/bluetooth.ask").split()[1:] == ["pair", "F0:F1:F2:F3:F4:01"] and until(lambda: me()["report"].get("bluetooth", {}).get("adapter") == "Intel"))
p = pid(); api("POST", f"/clients/{ID}/action", {"action": "message", "text": "Even opslaan: Windows herstart om 17 uur."}); time.sleep(6)
check("a message appears and Windows stays open under it", "window" in box("ps -eo args | grep thinclient/windo[w]") and me()["state"] == "connected" and pid() == p)
check("the session never crashed", "Traceback" not in box("cat /w/pc-session.log"))
print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
