#!/usr/bin/env python3
"""The installer's start list and the switch from the old server: ./start_list_test.py <openHAB url> <file with admin token> <container> <its address>
Only for a throwaway openHAB: it deletes every thin client there first. Afterwards cora starts from here and the others not yet, for pxe_test.py."""
import json, os, subprocess, sys, time, urllib.error, urllib.request
URL, KEY, BOX, ADDRESS = sys.argv[1], open(sys.argv[2]).read().strip(), sys.argv[3], sys.argv[4]; bad = 0
def http(method, path, body=None, token=True):
    q = urllib.request.Request(URL + path, method=method, data=None if body is None else json.dumps(body).encode(), headers={"Content-Type": "application/json", **({"Authorization": "Bearer " + KEY} if token else {})})
    try:
        with urllib.request.urlopen(q, timeout=20) as r: return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e: return e.code, None
def check(name, ok, info=""):
    global bad
    bad += not ok; print("ok  " if ok else "FAIL", name, "" if ok else info, flush=True)
def box(c, text=None): return subprocess.run(["docker", "exec", "-i", BOX, "sh", "-c", c], input=text, capture_output=True, text=True).stdout
get = lambda: http("GET", "/rest/thinclient")[1]
def until(f, s=10):
    end = time.time() + s
    while not (r := f()) and time.time() < end: time.sleep(0.3)
    return r
D = "/openhab/userdata/thinclient/"
for t in http("GET", "/rest/things")[1]:
    if t["UID"].startswith("thinclient:"): http("DELETE", "/rest/things/" + t["UID"] + "?force=true")
box(f"rm -f {D}start.json {D}start.done.json"); check("nothing there without a list", until(lambda: not get()["server"]["exists"]) and not get()["clients"])
text = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "../install/start.example.json")).read().replace("@ADDRESS@", ADDRESS)
box(f"cat > {D}start.json; chown openhab:openhab {D}start.json", text)
check("nobody else can start it", http("GET", "/rest/thinclient", token=False)[0] == 401 and "start.json" in box(f"ls {D}"))
get(); d = until(lambda: (lambda x: x if x["server"].get("status") == "ONLINE" and len(x["clients"]) == 3 else None)(get()))
check("opening the page sets up the server and the three PCs", d and [c["label"] for c in d["clients"]] == ["anna", "bert", "cora"], get())
check("with their Windows PC and user", [(c["config"]["rdpHost"], c["config"]["user"]) for c in d["clients"]] == [("192.168.50.101", "anna"), ("192.168.50.102", "bert"), ("192.168.50.103", "cora")], d["clients"])
check("cora and bert log in by themselves once their password is filled in; no password in the list", [c["config"]["autoLogin"] for c in d["clients"]] == [False, True, True] and not any(c["config"].get("passwordSaved") for c in d["clients"]))
check("the Windows PCs to choose from", d["server"]["config"]["windowsPcs"].count("=") == 4, d["server"])
check("all three start from here at once", not any(c["leftAlone"] for c in d["clients"]))
# the other way, PC by PC: while the old server is still on
old = "02:00:00:00:00:21, 02:00:00:00:00:22, 02:00:00:00:00:23"
check("put on the leave alone list", http("PUT", "/rest/thinclient/server", {"config": {"leaveAlone": old}})[0] == 200 and until(lambda: all(c["leftAlone"] for c in get()["clients"]) and get()["server"]["status"] == "ONLINE"))
check("the list is used once", box(f"ls {D}").split().count("start.done.json") == 1 and "start.json" not in box(f"ls {D}").split())
check("items for the automations", sum(i["name"].startswith(("ThinClient_cora", "ThinClient_Cora")) for i in http("GET", "/rest/items?fields=name")[1]) > 3)
i = next(c["id"] for c in d["clients"] if c["label"] == "cora")
check("cora: start from here", http("POST", f"/rest/thinclient/clients/{i}/start-here")[0] == 200)
check("only cora changes", until(lambda: [c["leftAlone"] for c in get()["clients"]] == [True, True, False] and get()["server"]["status"] == "ONLINE"), get()["clients"])
check("the others stay on the list", "02:00:00:00:00:23" in get()["server"]["config"]["leaveAlone"])
print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
