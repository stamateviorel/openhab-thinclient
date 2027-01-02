#!/usr/bin/env python3
"""Whole life of a thin client through a running openHAB: ./api_test.py http://127.0.0.1:18080 <file with an admin API token>
Only for a throwaway openHAB: it makes and deletes the server and a client."""
import json, re, sys, time, urllib.error, urllib.request
BASE, KEY = sys.argv[1], open(sys.argv[2]).read().strip()
MAC = "02:00:00:aa:bb:01"
bad = 0
def http(method, path, body=None, headers=None, raw=False):
    q = urllib.request.Request(BASE + path, method=method, data=None if body is None else json.dumps(body).encode(), headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(q, timeout=15) as r: code, t = r.status, r.read()
    except urllib.error.HTTPError as e: code, t = e.code, e.read()
    if raw: return code, t
    try: return code, json.loads(t)
    except ValueError: return code, t.decode(errors="replace")
A = {"Authorization": "Bearer " + KEY}
api = lambda m, p="", b=None: http(m, "/rest/thinclient" + p, b, A)
def check(name, ok, info=""):
    global bad
    bad += not ok
    print("ok  " if ok else "FAIL", name, "" if ok else info)
def until(f, s=8):
    end = time.time() + s
    while time.time() < end:
        r = f()
        if r: return r
        time.sleep(0.3)
    return f()
me = lambda: next((c for c in api("GET")[1]["clients"] if c["config"]["mac"] == MAC), None)
def clean():
    for t in http("GET", "/rest/things", headers=A)[1]:
        if t["UID"].startswith("thinclient:"): http("DELETE", "/rest/things/" + t["UID"] + "?force=true", headers=A)
    for i in http("GET", "/rest/items?tags=ThinClientItem", headers=A)[1]:  # left by a run that was stopped
        if i["name"].startswith("ThinClient_Test_Een"): http("DELETE", "/rest/items/" + i["name"], headers=A)
    until(lambda: not api("GET")[1]["server"]["exists"])
clean()
addr = api("GET")[1]["server"]["addresses"][0].split()[0]
check("bad server address refused", api("PUT", "/server", {"config": {"officeAddress": "1.2.3"}})[0] == 400)
check("client without server refused", api("POST", "/clients", {"label": "x", "config": {"mac": MAC}})[1] == {"error": "no-server"})
check("server saved", api("PUT", "/server", {"config": {"officeAddress": addr, "unknownWait": 60}})[0] == 200)
s = until(lambda: (lambda v: v if v.get("status") == "ONLINE" else None)(api("GET")[1]["server"]))
print("     server:", {k: s.get(k) for k in ("status", "statusDetail", "problem")} if s else api("GET")[1]["server"])
boot = lambda n=0: http("GET", f"/thinclient-boot/boot.ipxe?mac={MAC.replace(':', '-')}&model=NUC%20Test&serial=S1&n={n}", raw=True)[1].decode()
t = boot()
check("unknown PC is told to wait", "not registered" in t and "&n=5" in t, t)
check("after the waiting time it starts from its own disk", "exit" in boot(60) and "chain" not in boot(60))
check("unknown PC is listed", any(u["mac"] == MAC and u["model"] == "NUC Test" for u in api("GET")[1]["unknown"]), api("GET")[1]["unknown"])
inbox = http("GET", "/rest/inbox", headers=A)[1]
check("unknown PC is in openHAB's inbox", any(i["thingTypeUID"] == "thinclient:client" for i in inbox), inbox)
check("bad MAC refused", api("POST", "/clients", {"label": "x", "config": {"mac": "zz"}})[1] == {"error": "bad-mac"})
check("client without a Windows PC refused", api("POST", "/clients", {"label": "x", "config": {"mac": MAC}})[0] == 400)
check("unknown setting refused", api("POST", "/clients", {"label": "x", "config": {"mac": MAC, "evil": 1}})[0] == 400)
new = {"label": "Test Één", "createItems": True, "config": {"mac": "02-00-00-AA-BB-01", "rdpHost": "192.0.2.10", "user": "jan", "password": "ge heim|1", "autoLogin": True, "camera": False, "screenOffMinutes": 7}}
code, r = api("POST", "/clients", new)
check("client added", code == 200, r)
check("same MAC refused", api("POST", "/clients", new)[1] == {"error": "same-mac"})
c = until(me)
check("settings kept", c and c["config"]["rdpHost"] == "192.0.2.10" and c["config"]["camera"] is False and c["config"]["screenOffMinutes"] == 7 and c["config"]["sound"] is True, c)
check("password never shown", c and c["config"].get("passwordSaved") is True and "ge heim" not in json.dumps(api("GET")[1]))
check("no longer listed as unknown", not api("GET")[1]["unknown"])
check("gone from the inbox", until(lambda: not any(i["thingTypeUID"] == "thinclient:client" for i in http("GET", "/rest/inbox", headers=A)[1])))
mine = lambda: [i["name"] for i in http("GET", "/rest/items?tags=ThinClientItem", headers=A)[1] if i["name"].startswith("ThinClient_Test_Een")]
items = mine()
check("items made for automations", len(items) == 5, items)
t = boot()
if "no thin client image" in t:
    print("     (no image installed: start script not tested)"); sys.exit(1)
token = re.search(r"nn\.token=(\S+)", t)[1]
check("start script", all(x in t for x in ("vmlinuz", "root.squashfs", "nn.mac=" + MAC, "shim ")), t)
check("state: starting", me()["state"] == "starting")
mac_ = http("GET", f"/thinclient-boot/boot.ipxe?mac={MAC.replace(':', '-')}&model=iMac18,2&serial=S1&n=0", raw=True)[1].decode()
check("a Mac starts without the Secure Boot helper", "vmlinuz" in mac_ and "shim" not in mac_ and mac_.rstrip().endswith("boot"), mac_)
P = {"X-Start-Token": token}
st = lambda m=MAC, h=P: http("GET", "/thinclient-boot/settings?mac=" + m, headers=h)
code, v = st()
check("PC gets its settings", code == 200 and v["password"] == "ge heim|1" and v["name"] == "test-een" and v["sshKey"].startswith("ecdsa-sha2-"), v)
check("not without its token", st(h={"X-Start-Token": "x"})[0] == 403 and st(m="02:00:00:aa:bb:02")[0] == 403)
rep = lambda **k: http("POST", "/thinclient-boot/report?mac=" + MAC, {"state": "login", "hostKey": "ecdsa-sha2-nistp256 AAAA", "uptime": 60, "load": 12.4, "memory": 30, "temperature": 45, "screens": "2", "model": "NUC Test", "image": "t", **k}, P)
code, r = rep()
check("report accepted, settings unchanged", code == 200 and r["settings"] == v["hash"], r)
check("state: login", me()["state"] == "login" and me()["status"] == "ONLINE")
rep(state="connected"); rep(state="login", detail="login-failed")
ev = [e["event"] for e in api("GET")[1]["events"]]
check("events", all(e in ev for e in ("STARTING", "STARTED", "CONNECTED", "DISCONNECTED", "LOGIN_FAILED")), ev)
state = lambda n: http("GET", f"/rest/items/{n}/state", headers={**A, "Accept": "text/plain"})[1]
check("item follows", until(lambda: state("ThinClient_Test_Een_Connected") == "OFF" and state("ThinClient_Test_Een_State") == "login"), [(i, state(i)) for i in items])
check("edit", api("PUT", "/clients/" + me()["id"], {"label": "Test 2", "config": {"rdpHost": "192.0.2.11"}})[0] == 200)
check("password stays when it is left empty", until(lambda: me() and me()["label"] == "Test 2" and me()["config"]["rdpHost"] == "192.0.2.11" and me()["config"]["passwordSaved"]), me())
check("the PC sees new settings", until(lambda: rep()[1].get("settings") != v["hash"]))
check("a list of Windows PCs that cannot be read is refused", all(api("PUT", "/server", {"config": {"windowsPcs": x}})[0] == 400 for x in ("cora", "a = 1.2.3.4:99999", "= 1.2.3.4", "a = b/c")))
h = rep()[1]["settings"]
check("list of Windows PCs", api("PUT", "/server", {"config": {"windowsPcs": "Bureau é = 192.0.2.11 jan; Tweede pc = srv-2:3390 DOM\\piet p; Derde = 192.0.2.13"}})[0] == 200)
check("the PC sees the new list", until(lambda: rep()[1].get("settings") != h))
w = st()[1]
check("and gets it", w["windows"] == [{"name": "Bureau é", "host": "192.0.2.11", "port": 3389, "user": "jan"}, {"name": "Tweede pc", "host": "srv-2", "port": 3390, "user": "DOM\\piet p"}, {"name": "Derde", "host": "192.0.2.13", "port": 3389, "user": ""}], w["windows"])
check("its own time for the screens, sleep after 30 minutes and a new login by default", (w["screenOffMinutes"], w["sleepMinutes"], w["loginAfterScreenOff"]) == (7, 30, True), w)
api("PUT", "/clients/" + me()["id"], {"label": "Test 2", "config": {"chooseWindows": False}})
check("no list for a PC that may not choose", until(lambda: st()[1].get("windows") == []))
edit = lambda **k: api("PUT", "/clients/" + me()["id"], {"label": "Test 2", "config": k})[0]
LAYOUT = [{"id": "DP-1", "x": 0, "y": 0, "mode": "1920x1080", "scale": 125, "rotate": "left", "main": True, "on": True}, {"id": "eDP-1", "x": 864, "y": 0, "main": False, "on": False}]
h = rep()[1]["settings"]
check("places of the screens saved", edit(layout=json.dumps(LAYOUT)) == 200 and json.loads(until(lambda: me()["config"]["layout"])) == LAYOUT, me()["config"])
check("and the PC gets them", until(lambda: rep()[1]["settings"] != h) and json.loads(st()[1]["layout"]) == LAYOUT)
check("other settings leave them alone", edit(screens="all") == 200 and json.loads(me()["config"]["layout"]) == LAYOUT)
check("bad places refused", all(edit(layout=x if isinstance(x, str) else json.dumps(x)) == 400 for x in ("{", "[1]", '"x"', [{"x": 1}], [{"id": "a b"}], [{"id": "A", "mode": "big"}], [{"id": "A", "scale": 5}], [{"id": "A", "rotate": "up"}], [{"id": "A", "main": True}, {"id": "B", "main": True}], [{"id": "A"}] * 2, [{"id": f"A{i}"} for i in range(9)], [{"id": "A", "x": 99999}])))
check("no places again", edit(layout="[]") == 200 and until(lambda: me()["config"]["layout"] == "") is True)
rep(monitors=[{"n": 1, "id": "DP-1"}], hw={"net": "e1000e +"})
rep(state="asleep")
check("screens and hardware stay visible while it sleeps", me()["report"]["monitors"] == [{"n": 1, "id": "DP-1"}] and me()["report"]["hw"] == {"net": "e1000e +"}, me()["report"])
check("asleep is no fault for rules that watch the Things", me()["status"] == "ONLINE"); check("asleep", me()["state"] == "asleep" and until(lambda: state("ThinClient_Test_Een_Power") == "OFF" or state("ThinClient_Test_Een_State") == "asleep"))
time.sleep(45); check("still asleep after a silence", me()["state"] == "asleep")
thing = "/rest/things/thinclient:client:server:" + me()["id"].split(":")[-1]
for on in ("false", "true"):  # a new handler, as after a restart of openHAB
    until(lambda: http("PUT", thing + "/enable", on == "true", A)[0] == 200); time.sleep(3)
time.sleep(25); check("still asleep with a new handler, as after a restart of openHAB", me()["state"] == "asleep" and me()["status"] == "ONLINE", me())
rep(); check("awake again", me()["state"] == "login" and me()["status"] == "ONLINE" and [e["event"] for e in api("GET")[1]["events"][:2]] == ["AWAKE", "ASLEEP"], api("GET")[1]["events"][:3])
check("wake", api("POST", f"/clients/{me()['id']}/action", {"action": "wake"})[0] == 200)
check("unknown action refused", api("POST", f"/clients/{me()['id']}/action", {"action": "format"})[0] == 400)
check("no sleep test or numbers on a PC that is not there", all(api("POST", f"/clients/{me()['id']}/action", {"action": a})[0] == 502 for a in ("sleeptest", "numbers")))
check("command on a PC that is not there gives a clear answer", api("POST", f"/clients/{me()['id']}/command", {"command": "id"})[0] == 502)
KEPT = {"00:AA/11:BB/info": "[LinkKey]\nKey=SECRET1"}
pair = lambda m="GET", b=None, h=P, mac=MAC: http(m, "/thinclient-boot/bluetooth?mac=" + mac, b, h)
check("Bluetooth: nothing kept yet", pair() == (200, {}), pair())
check("what the PC is paired with is kept", pair("POST", KEPT)[0] == 200 and pair() == (200, KEPT), pair())
check("only for that PC", all(c == 403 for c in (pair(h={})[0], pair(h={"X-Start-Token": "x"})[0], pair("POST", {}, {})[0], pair(mac="02:00:00:aa:bb:02")[0])) and pair()[1] == KEPT)
check("too much is refused, and what was there stays", pair("POST", {"a": "x" * 300000})[0] >= 400 and pair()[1] == KEPT)
rep(bluetooth={"adapter": "Intel", "on": True, "devices": [{"address": "F0:F1:F2:F3:F4:01", "name": "Muis", "kind": "mouse", "connected": True}]})
check("the page sees the devices, never the keys", me()["report"]["bluetooth"]["devices"][0]["name"] == "Muis" and "SECRET1" not in json.dumps(api("GET")[1]) and http("GET", "/thinclient/keys/bluetooth-020000aabb01.json")[0] in (401, 403, 404))
bt = lambda t: api("POST", f"/clients/{me()['id']}/action", {"action": "bluetooth", "text": t})
check("a wrong Bluetooth request is refused", all(bt(t)[0] == 400 for t in ("", "scan; reboot", "pair", "pair zz", "pair F0:F1:F2:F3:F4:01 x", "forget $(id)", "scan\nreboot")), bt("scan; reboot"))
check("a good one to a PC that is not there gives a clear answer", bt("scan")[0] == 502 and bt("pair F0:F1:F2:F3:F4:01")[0] == 502, bt("scan"))
rep(state="off")
check("off, and that is no fault either", me()["state"] == "off" and me()["status"] == "ONLINE")
check("deleted", api("DELETE", "/clients/" + me()["id"])[0] == 200 and until(lambda: me() is None) is True)
check("its items are gone", not mine())
check("its token no longer works", st()[0] == 403)
api("POST", "/clients", new); until(me); P = {"X-Start-Token": re.search(r"nn\.token=(\S+)", boot())[1]}
check("deleted and added again: its Bluetooth keys were deleted too", pair(h=P) == (200, {}), pair(h=P)); api("DELETE", "/clients/" + me()["id"]); until(lambda: not me())
pages = http("GET", "/rest/ui/components/ui:page", headers=A)[1]
check("no page of ours in the openHAB menu", not any("thin" in p["uid"].lower() for p in pages), pages)
clean()
print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
