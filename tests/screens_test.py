#!/usr/bin/env python3
"""Where the screens go, in every case that is hard to try with real ones: ./screens_test.py"""
import json, os, random, sys, types
S = types.ModuleType("screens"); exec(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "../image/files/usr/lib/thinclient/screens")).read(), S.__dict__)
bad = 0
def check(name, ok, info=""):
    global bad
    bad += not ok; print("ok  " if ok else "FAIL", name, "" if ok else info)
EDID = ("00ffffffffffff004c2d000000000000" "00000000000000000000000000000000" "00000000000000000000000000000000" "000000000000000000fc004c533237443330304700000a" ).ljust(256, "0")
def head(n, mode, mm, now=""): return f"{n} connected {now}(normal left inverted right x axis y axis) {mm[0]}mm x {mm[1]}mm\n\tEDID: \n" + "".join(f"\t\t{EDID[i:i+32]}\n" for i in range(0, 256, 32)) + f"   {mode}     60.00*+  50.00\n   1600x900      60.00\n   1280x720      60.00    59.94\n"
XR = "Screen 0: minimum 320 x 200, current 5888 x 1152, maximum 16384 x 16384\n" + head("eDP-1", "4096x2304", (475, 267), "primary 2048x1152+0+0 ") + head("DP-2", "1920x1080", (598, 336)) + head("DP-10", "1920x1080", (598, 336)) + "HDMI-1 disconnected (normal left inverted right x axis y axis)\n"
A = S.outputs(XR)
check("reads xrandr", S.plugged(A) == ["DP-2", "DP-10", "eDP-1"] and A["HDMI-1"] is None and A["eDP-1"]["now"] == [2048, 1152, 0, 0] and A["DP-2"]["best"] == "1920x1080" and A["DP-2"]["modes"] == ["1920x1080", "1600x900", "1280x720"], A)
check("the screen's own name", S.name(A["DP-2"]["edid"]) == "LS27D300G", S.name(A["DP-2"]["edid"])); check("no name in rubbish", S.name("zz") == S.name("00ff") == S.name("") == "")
where = lambda r: {x["id"]: (x["x"], x["y"], x["w"], x["h"]) for x in r}
main = lambda r: [x["id"] for x in r if x["main"]]
p = S.plan(A); check("no wishes: next to each other, a 21 inch 4K twice as big", where(p) == {"DP-2": (0, 0, 1920, 1080), "DP-10": (1920, 0, 1920, 1080), "eDP-1": (3840, 0, 2048, 1152)} and main(p) == ["DP-2"], where(p))
W = lambda *e: json.dumps([dict(zip(("id", "x", "y"), v[:3]), **(v[3] if len(v) > 3 else {})) for v in e])
three = W(("DP-2", -1920, 72), ("eDP-1", 0, 0, {"main": True}), ("DP-10", 2048, 72))
p = S.plan(A, three); check("the main one in the middle", where(p) == {"DP-2": (0, 72, 1920, 1080), "eDP-1": (1920, 0, 2048, 1152), "DP-10": (3968, 72, 1920, 1080)} and main(p) == ["eDP-1"] and p[0]["id"] == "eDP-1", where(p))
c = " ".join(S.command(A, p)); check("the command", "--output eDP-1 --mode 4096x2304 --pos 1920x0 --rotate normal --scale 0.5x0.5 --filter nearest --primary" in c and "--output HDMI-1 --off" in c and c.count("--primary") == 1 and "--scale 1x1" not in c, c)
z = {**A, "DP-2": {**A["DP-2"], "now": [1536, 864, 0, 0]}}; check("back from 125 % to 100 %", " ".join(S.command(z, S.plan(z))).count("--scale 1x1") == 1); check("a graphics card that cannot scale", all(r["scale"] == 100 for r in S.plan(A, three, plain=True)) and S.plan(A, three, plain=2)[0]["rotate"] == "normal" and "--scale" not in " ".join(S.command({k: v and {**v, "now": None} for k, v in A.items()}, S.plan(A, three, plain=True))))
p = S.plan({**A, "eDP-1": None}, three); check("the middle one is missing: the others close up", where(p) == {"DP-2": (0, 0, 1920, 1080), "DP-10": (1920, 0, 1920, 1080)} and len(main(p)) == 1, where(p))
p = S.plan(A, W(("DP-10", 0, 0, {"main": True}), ("DP-2", 0, -1080))); check("above each other; one openHAB does not know comes on the right", where(p) == {"DP-10": (0, 1080, 1920, 1080), "DP-2": (0, 0, 1920, 1080), "eDP-1": (1920, 1080, 2048, 1152)} or where(p)["eDP-1"][0] == 1920, where(p))
p = S.plan(A, W(("DP-2", 0, 0, {"rotate": "left"}), ("DP-10", 1080, 400, {"mode": "1600x900"}), ("eDP-1", 2680, 0, {"on": False}))); check("turned, another resolution, and one switched off", where(p) == {"DP-2": (0, 0, 1080, 1920), "DP-10": (1080, 400, 1600, 900)}, where(p))
check("all switched off: used all the same", len(S.plan(A, W(*((n, 0, 0, {"on": False}) for n in S.plugged(A))))) == 3)
check("only the main screen", where(S.plan(A, three, "first")) == {"eDP-1": (0, 0, 2048, 1152)})
check("one resolution for all, as before", S.plan(A, "", "all", "1280x720")[0]["mode"] == "1280x720"); check("a resolution the screen does not have", S.plan(A, W(("DP-2", 0, 0, {"mode": "5120x2880"})))[0]["mode"] == "1920x1080")
for t in ("{", "null", "3", '"x"', "[1]", '[{"x":1}]', '[{"id":"DP-2","x":"a","y":null,"scale":"b","rotate":7,"mode":5}]'): check("rubbish from openHAB: " + t, len(S.plan(A, t)) == 3)
check("no screen at all", S.plan({"DP-1": None}) == [] and S.describe({"DP-1": None}, []) == [])
d = S.describe(A, S.plan(A, W(("DP-10", 0, 0, {"on": False})))); check("what openHAB shows", [(x["n"], x["id"], x["on"]) for x in d] == [(1, "DP-2", True), (2, "DP-10", False), (3, "eDP-1", True)] and len(json.dumps(d)) < 4000, d)
r = random.Random(3); wrong = []
for i in range(20000):
    n = r.randint(1, 5); a = {f"DP-{k}": {"modes": [m, "1024x768"], "best": m, "edid": "", "now": None, "mm": [r.choice([300, 480, 600, 1200]), 300]} for k in range(1, n + 1) for m in [r.choice(["1920x1080", "2560x1440", "3840x2160", "1366x768", "4096x2304"])]}
    w = json.dumps([{"id": f"DP-{k}", "x": r.randint(-4000, 4000) // 40 * 40, "y": r.randint(-2000, 2000) // 40 * 40, "scale": r.choice([0, 100, 125, 150, 175, 200, 300]), "rotate": r.choice(S.TURNS), "main": r.random() < .3, "on": r.random() > .1} for k in range(1, n + 1) if r.random() < .8])
    p = S.plan(a, w); left = p[1:]; seen = p[:1]
    while (x := next((x for x in left if any(S.beside(x, y) for y in seen)), None)): left.remove(x); seen.append(x)
    if left or any(S.over(x, y) for x in p for y in p if x is not y) or len(main(p)) != 1 or min(x["x"] for x in p) or min(x["y"] for x in p) or any(x["w"] % 2 for x in p): wrong.append((w, where(p)))
check("20000 random arrangements: never over each other, never apart, one main screen", not wrong, (len(wrong), wrong[:1]))
print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
