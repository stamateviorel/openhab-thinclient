#!/usr/bin/env python3
"""Runs inside the image on a test machine (bluetooth_test.sh run): our Bluetooth program, the real BlueZ and PipeWire, and devices that are not there."""
import glob, http.server, json, os, re, signal, shutil, socket, struct, subprocess, sys, threading, time, wave
RUN, bad, kids, ONLY = "/run/thinclient/", 0, [], sys.argv[1:]  # parts: mouse headset keyboard stranger restart; none = all
T = time.time()
part = lambda n: not ONLY or n in ONLY  # debug: the devices tell everything
def check(name, ok, info=""):
    global bad
    bad += not ok; print(f"{time.time() - T:4.0f}", "ok  " if ok else "FAIL", name, "" if ok else (info if isinstance(info, str) else "\n".join(map(str, info)) if isinstance(info, tuple) else str(info))[:6000 if ONLY else 600], flush=True)
def until(f, s=15):
    end = time.time() + s
    while time.time() < end:
        try:
            if r := f(): return r
        except (OSError, ValueError, KeyError, IndexError, TypeError, StopIteration): pass
        time.sleep(0.2)
    return None
def go(name, *a, **k):
    p = subprocess.Popen(a, stdout=open(f"/tmp/{name}.log", "a"), stdin=subprocess.DEVNULL, stderr=subprocess.STDOUT, start_new_session=True, **k); kids.append(p); return p
out = lambda *a, **k: subprocess.run(a, capture_output=True, text=True, timeout=30, **k).stdout
log = lambda n: open(f"/tmp/{n}.log").read()
state = lambda: json.load(open(RUN + "bluetooth.json"))
nn = lambda *a: subprocess.run(["bash", "/usr/local/bin/nn-thin", "bluetooth", *a], capture_output=True, text=True)
def wav(name, rate, channels, seconds=20):
    with wave.open(name, "wb") as f: f.setnchannels(channels); f.setsampwidth(2); f.setframerate(rate); f.writeframes(bytes(range(256)) * (rate * channels * 2 * seconds // 256))
def order(who, line): open(f"/tmp/{who}.orders", "a").write(line + "\n")
def there(where, name): return next((d for d in state().get(where, []) if d["name"] == name), None)

class Openhab(http.server.BaseHTTPRequestHandler):  # only what the program asks of it
    kept, sent, deaf = {}, 0, False
    def do_GET(self):
        if Openhab.deaf: self.send_error(503); return
        self.answer(Openhab.kept)
    def do_POST(self):
        Openhab.kept = json.loads(self.rfile.read(int(self.headers["Content-Length"]))); Openhab.sent += 1; self.answer({})
    def answer(self, o):
        assert self.headers["X-Start-Token"] == "t" and self.path == "/thinclient-boot/bluetooth?mac=02-00-00-00-00-21", self.path
        b = json.dumps(o).encode(); self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def log_message(self, *a): pass
http.server.ThreadingHTTPServer.allow_reuse_address = True
threading.Thread(target=http.server.ThreadingHTTPServer(("127.0.0.1", 18099), Openhab).serve_forever, daemon=True).start()
def pc():
    """The PC starts: nothing on it, only what openHAB kept."""
    shutil.rmtree("/var/lib/bluetooth", True); os.makedirs("/var/lib/bluetooth", 0o700)
    for f in ("bluetooth.json", "bluetooth.ask"):
        if os.path.exists(RUN + f): os.unlink(RUN + f)
    a = go("bluetooth", "python3", "-I", "/usr/lib/thinclient/bluetooth"); time.sleep(2)  # no systemd here: it starts BlueZ by hand
    return a, go("bluetoothd", "/usr/libexec/bluetooth/bluetoothd", "-n")
def off(*what):
    for p in what: os.killpg(p.pid, signal.SIGTERM); p.wait()
thin = lambda *a: ["runuser", "-u", "thin", "--", "env", "XDG_RUNTIME_DIR=/run/user/1000", "DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus", *a]
sinks = lambda: out(*thin("pw-dump"))
def speaker(): return next((o["info"]["props"] for o in json.loads(sinks()) if o["type"].endswith("Node") and o["info"]["props"].get("node.name", "").startswith("bluez_output")), None)

def moves():
    ev = until(lambda: [e for e in glob.glob("/dev/input/event*") if "MX Test" in open(f"/sys/class/input/{e[11:]}/device/name").read()], 25)
    if not ev: return "no input device"
    p = subprocess.Popen(["timeout", "8", "evtest", ev[0]], stdout=subprocess.PIPE, text=True); time.sleep(1.5)
    for _ in range(3): order("mouse", "move"); time.sleep(0.3)
    return "REL_X" in p.communicate()[0]

try:
    for f in glob.glob("/tmp/*.log") + glob.glob("/tmp/*.orders"): os.unlink(f)
    os.makedirs(RUN, exist_ok=True); os.makedirs("/run/dbus", exist_ok=True); os.makedirs("/run/user/1000", 0o700, exist_ok=True); shutil.chown("/run/user/1000", "thin", "thin")
    open("/tmp/cmdline", "w").write("boot=live nn.server=http://127.0.0.1:18099/thinclient-boot nn.mac=02:00:00:00:00:21 nn.token=t"); out("mount", "--bind", "/tmp/cmdline", "/proc/cmdline")
    subprocess.run(["sh", "-c", "[ -s /etc/machine-id ] || dbus-uuidgen > /etc/machine-id; rm -f /run/dbus/pid"]); go("dbus", "dbus-daemon", "--system", "--nofork", "--nopidfile"); until(lambda: os.path.exists("/run/dbus/system_bus_socket"))
    go("radio", "/bumble/btvirt", "-l5"); radios = until(lambda: len([h for h in glob.glob("/sys/class/bluetooth/hci*") if ":" not in h]) == 5); check("five virtual radios", radios, log("radio"))
    who = {"mouse": "1", "headset": "2", "keyboard": "3", "stranger": "4"}; env = {**os.environ, "PYTHONPATH": "/bumble/lib", **({"BUMBLE": "DEBUG"} if "debug" in ONLY else {})}
    for w, n in who.items(): open(f"/tmp/{w}.orders", "w").close(); go(w, "python3", "/tmp/bluetooth_devices.py", w, n, f"/tmp/{w}.orders", env=env)
    for w in who: check(f"the {w} is on", until(lambda: "ready" in log(w)), log(w))
    go("session-bus", *thin("dbus-daemon", "--session", "--nofork", "--address=unix:path=/run/user/1000/bus")); until(lambda: os.path.exists("/run/user/1000/bus"))
    for p in ("pipewire", "pipewire-pulse", "wireplumber"): go(p, *thin(p)); time.sleep(0.5)
    if ONLY: go("btmon", "btmon", "-T")
    radio = pc()
    check("Bluetooth is on, nothing paired", until(lambda: state()["on"] and state()["devices"] == [] and not state()["searching"]), log("bluetooth") + log("bluetoothd"))
    if not state().get("adapter"): sys.exit("no radio: the rest makes no sense")

    check("closed for others, from the start", until(lambda: "false" in out("busctl", "--system", "get-property", "org.bluez", "/org/bluez/hci0", "org.bluez.Adapter1", "Pairable"), 5))

    # searching
    check("a wrong request is refused", nn("pair", "rubbish").returncode == 2 and nn("erase").returncode == 2)
    nn("scan"); until(lambda: there("found", "MX Test 3S") and there("found", "Zone Test") and there("found", "Keys Test"), 25); s = state()
    check("found: mouse, headset and keyboard, each with its kind; no phone", {d["name"]: d["kind"] for d in s["found"]} == {"MX Test 3S": "mouse", "Zone Test": "headset", "Keys Test": "keyboard"}, s)

    # the mouse
    if part("mouse"):
        before = set(glob.glob("/dev/input/event*")); nn("pair", there("found", "MX Test 3S")["address"])
        check("the mouse is paired and connected", until(lambda: (there("devices", "MX Test 3S") or {}).get("connected") and state()["note"]["what"] == "ready", 40), (state(), log("bluetooth"), log("mouse")))
        check("its battery", until(lambda: there("devices", "MX Test 3S").get("battery") == 80), state()); check("the search has stopped", not state()["searching"])
        new = until(lambda: set(glob.glob("/dev/input/event*")) - before)
        check("moving it moves the pointer", moves() is True, log("mouse")[-400:])
        check("openHAB keeps it, with its key", until(lambda: any("LongTermKey" in t for t in Openhab.kept.values())), Openhab.kept.keys())

    # the headset
    if part("headset"):
        headset = there("found", "Zone Test")["address"]; nn("pair", headset)
        check("the headset is paired and connected", until(lambda: (there("devices", "Zone Test") or {}).get("connected") and state()["note"]["what"] == "ready", 40), (state(), log("bluetooth"), log("headset")))
        check("it is a loudspeaker for the PC", until(speaker, 20), log("wireplumber")[-500:])
        check("and the one that is used", until(lambda: "Zone Test" in out(*thin("wpctl", "inspect", "@DEFAULT_AUDIO_SINK@")) or "bluez_output" in out(*thin("wpctl", "inspect", "@DEFAULT_AUDIO_SINK@"))), out(*thin("wpctl", "status")))
        check("not made softer by the PC", "1.00" in out(*thin("wpctl", "get-volume", "@DEFAULT_AUDIO_SINK@")), out(*thin("wpctl", "get-volume", "@DEFAULT_AUDIO_SINK@")))
        def count(): order("headset", "count"); time.sleep(0.6); return [int(x) for x in re.findall(r"music (\d+) speech (\d+)", log("headset"))[-1]]
        n = count(); wav("/tmp/noise.wav", 48000, 2); played = go("play", *thin("pw-cat", "-p", "/tmp/noise.wav"))
        check("sound arrives in it", until(lambda: count()[0] > n[0] + 100, 12), (n, count(), log("play"))); off(played)  # an emulated radio is slow: how it sounds is for a real one
        src = open("/usr/lib/thinclient/session").read(); ns = dict(glob=glob, socket=socket, struct=struct, array=__import__("array"), fcntl=__import__("fcntl")); exec(src[src.index("def on_headset"):src.index("def one(")], ns); call = ns["on_headset"]
        check("no call: the PC may rest", call() is False)
        if os.path.exists("/tmp/voice.wav"): os.unlink("/tmp/voice.wav")
        rec, other = go("rec", *thin("timeout", "12", "pw-cat", "-r", "--rate", "16000", "--channels", "1", "--format", "s16", "/tmp/voice.wav")), go("play", *thin("pw-cat", "-p", "/tmp/noise.wav"))
        check("Windows opens the microphone: the headset switches to speech", until(lambda: "microphone on" in log("headset"), 10), (out(*thin("wpctl", "status")), log("rec"), log("headset")[-200:], log("wireplumber")[-1500:]))
        check("and the PC counts as in use", until(call, 5)); as_thin = out(*thin("python3", "-c", "import glob,socket,struct,array,fcntl\n" + src[src.index("def on_headset"):src.index("def one(")] + "\nprint(on_headset())")); check("also asked by the screen's own user", "True" in as_thin, as_thin)
        until(lambda: count()[1] > 100 and os.path.getsize("/tmp/voice.wav") > 20000, 12); heard = os.path.exists("/tmp/voice.wav") and os.path.getsize("/tmp/voice.wav"), log("rec"); off(rec, other); check("after the call the good sound is back", until(lambda: "microphone off" in log("headset") and not call(), 15), log("headset")); check("speech went both ways", count()[1] > 100 and heard[0] > 20000, (count(), heard))

    # the keyboard
    if part("keyboard"):
        nn("pair", there("found", "Keys Test")["address"]); code = until(lambda: state()["note"]["what"] == "code" and state()["note"]["code"], 20); check("the keyboard asks for a code", code and re.fullmatch(r"\d{6}", code), state())
        order("keyboard", f"code {code}"); check("typed: it is paired", until(lambda: (there("devices", "Keys Test") or {}).get("connected") and state()["note"]["what"] == "ready", 30), (state(), log("bluetooth")[-600:], log("keyboard")))
        check("openHAB keeps them all", until(lambda: sum(k.endswith("info") for k in Openhab.kept) == len(state()["devices"])), Openhab.kept.keys())

    # a stranger
    if part("stranger"):
        mine = re.search(r"([0-9A-F]{2}:){5}[0-9A-F]{2}", next(iter(Openhab.kept)))[0]; order("stranger", "intrude " + mine); until(lambda: re.search("intruder|intrude failed", log("stranger")), 30)
        check("nobody pairs from outside", "intrude failed" in log("stranger") and "intruder is in" not in log("stranger") and not there("devices", "Stranger"), log("stranger"))

    # the PC starts again, openHAB answers late
    if part("restart"):
        off(*radio); until(lambda: log("mouse").rstrip().endswith("disconnected"), 10); kept = dict(Openhab.kept); Openhab.deaf = True; radio = pc(); time.sleep(3)
        check("without openHAB nothing is thrown away", Openhab.kept == kept and not glob.glob("/var/lib/bluetooth/*/*/info")); off(radio[1]); Openhab.deaf = False; until(lambda: glob.glob("/var/lib/bluetooth/*/*/info"), 12); radio = radio[0], go("bluetoothd", "/usr/libexec/bluetooth/bluetoothd", "-n")
        check("after a restart the mouse is back by itself", until(lambda: there("devices", "MX Test 3S")["connected"], 40), (state(), log("bluetoothd")[-600:], log("mouse")[-300:])); check("and works", moves() is True, log("mouse")[-300:])
        check("the PC calls the headset", until(lambda: there("devices", "Zone Test")["connected"], 40), (state(), log("bluetooth")[-900:], log("bluetoothd")[-900:], log("headset")[-300:])); not part("keyboard") or check("the keyboard is back too", until(lambda: there("devices", "Keys Test")["connected"], 30), state())

        # taking one away
        mouse = there("devices", "MX Test 3S")["address"]; nn("forget", mouse); check("removed", until(lambda: not there("devices", "MX Test 3S")), state()); check("openHAB forgets its key too", until(lambda: not any(mouse in k for k in Openhab.kept) and Openhab.kept), Openhab.kept.keys())

    check("nothing went wrong in our program", "Traceback" not in log("bluetooth"), log("bluetooth")[-900:])
finally:
    for p in reversed(kids):
        try: os.killpg(p.pid, signal.SIGTERM); p.wait(5)
        except (OSError, subprocess.TimeoutExpired): pass
    out("umount", "/proc/cmdline")
print("all good" if not bad else f"{bad} wrong"); sys.exit(bad > 0)
