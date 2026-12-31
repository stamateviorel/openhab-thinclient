#!/usr/bin/env python3
"""Walks the management page in a real browser: ./web_test.py <openHAB url> <chrome> <admin user> <password> <folder for pictures>
Only for a throwaway openHAB. LIST=anna, PC=<label>, SCREEN=<label>, PLACES=<label> <mac> and BLUETOOTH=<label> <mac> do only the start list, the SSH window, the screen, or a tab. Standard library only (a small WebSocket client for Chrome's debugging port)."""
import base64, json, os, socket, struct, subprocess, sys, tempfile, time, urllib.error, urllib.request
URL, CHROME, USER, PASSWORD, OUT = sys.argv[1:6]
os.makedirs(OUT, exist_ok=True)
bad = 0
def check(name, ok, info=""):
    global bad
    bad += not ok
    print("ok  " if ok else "FAIL", name, "" if ok else str(info)[:300], flush=True)

class Page:
    def __init__(self, ws):
        host, path = ws[5:].split("/", 1); h, p = host.split(":")
        self.s = socket.create_connection((h, int(p)), 10); self.n = 0; self.log = []; self.buf = b""
        self.s.sendall(f"GET /{path} HTTP/1.1\r\nHost: {host}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {base64.b64encode(os.urandom(16)).decode()}\r\nSec-WebSocket-Version: 13\r\n\r\n".encode())
        while b"\r\n\r\n" not in self.buf: self.buf += self.s.recv(4096)
        self.buf = self.buf.split(b"\r\n\r\n", 1)[1]
    def take(self, n):
        while len(self.buf) < n:
            d = self.s.recv(65536)
            if not d: raise EOFError
            self.buf += d
        r, self.buf = self.buf[:n], self.buf[n:]
        return r
    def frame(self):
        out = b""
        while True:
            a, b = self.take(2); n = b & 127
            if n == 126: n = struct.unpack(">H", self.take(2))[0]
            elif n == 127: n = struct.unpack(">Q", self.take(8))[0]
            out += self.take(n)
            if a & 128: return out
    def call(self, method, **params):
        self.n += 1; d = json.dumps({"id": self.n, "method": method, "params": params}).encode(); k = os.urandom(4)
        head = b"\x81" + (bytes([128 | len(d)]) if len(d) < 126 else bytes([254]) + struct.pack(">H", len(d)) if len(d) < 65536 else bytes([255]) + struct.pack(">Q", len(d)))
        self.s.sendall(head + k + bytes(c ^ k[i % 4] for i, c in enumerate(d)))
        self.s.settimeout(20)
        while True:
            m = json.loads(self.frame())
            if m.get("method") == "Runtime.exceptionThrown": self.log.append(m["params"]["exceptionDetails"].get("exception", {}).get("description", str(m)))
            if m.get("method") == "Log.entryAdded" and m["params"]["entry"]["level"] == "error": self.log.append(m["params"]["entry"]["text"] + " " + m["params"]["entry"].get("url", ""))
            if m.get("id") == self.n:
                if "error" in m: raise RuntimeError(m["error"])
                return m["result"]
    def js(self, code):
        r = self.call("Runtime.evaluate", expression=code, awaitPromise=True, returnByValue=True)
        if "exceptionDetails" in r: raise RuntimeError(r["exceptionDetails"].get("exception", {}).get("description", r))
        return r["result"].get("value")
    def until(self, code, s=25):
        end = time.time() + s
        while time.time() < end:
            try:
                if self.js("!!(" + code + ")"): return True
            except (RuntimeError, KeyError): pass
            time.sleep(0.2)
        return False
    def go(self, url): self.call("Page.navigate", url=url); time.sleep(0.6)
    def size(self, w, h, phone=False): self.call("Emulation.setDeviceMetricsOverride", width=w, height=h, deviceScaleFactor=1, mobile=phone)
    def picture(self, name):
        time.sleep(0.3)
        with open(f"{OUT}/{name}.png", "wb") as f: f.write(base64.b64decode(self.call("Page.captureScreenshot", format="png")["data"]))
    def click(self, text, within="document"):
        """A real mouse click on the visible button with this text, so a covered button is noticed."""
        r = self.js(f"""(() => {{ const b = [...{within}.querySelectorAll('button')].filter(b => b.textContent.trim() === {json.dumps(text)} && b.offsetParent && !b.disabled).pop(); if (!b) return null;
          b.scrollIntoView({{block: 'center'}}); const r = b.getBoundingClientRect(), x = r.x + r.width / 2, y = r.y + r.height / 2; return b.contains(document.elementFromPoint(x, y)) ? [x, y] : 'covered'; }})()""")
        if not isinstance(r, list): raise RuntimeError(f"button '{text}': {r}")
        for t in ("mousePressed", "mouseReleased"): self.call("Input.dispatchMouseEvent", type=t, x=r[0], y=r[1], button="left", clickCount=1)
    def click_link(self, text): self.press(f"[...document.querySelectorAll('nav a')].find(a => a.textContent === {json.dumps(text)})")
    def press(self, what):
        r = self.js(f"(() => {{ const b = {what}; b.scrollIntoView({{block: 'nearest'}}); const r = b.getBoundingClientRect(), x = r.x + Math.min(40, r.width / 2), y = r.y + r.height / 2; return b.contains(document.elementFromPoint(x, y)) ? [x, y] : 'covered'; }})()")
        if not isinstance(r, list): raise RuntimeError(f"{what}: {r}")
        for t in ("mousePressed", "mouseReleased"): self.call("Input.dispatchMouseEvent", type=t, x=r[0], y=r[1], button="left", clickCount=1)
    def fill(self, name, value, form="#clientForm"):
        self.js(f"(() => {{ const i = document.querySelector('{form} [name=\"{name}\"]'); if (i.type === 'checkbox') {{ if (i.checked !== {json.dumps(value)}) i.click(); }} else {{ i.value = {json.dumps(value)}; i.dispatchEvent(new Event('input', {{bubbles: true}})); }} }})()")

port = 9333
prof = tempfile.mkdtemp(dir=OUT)
chrome = subprocess.Popen([CHROME, "--headless=new", "--no-sandbox", "--disable-gpu", "--disable-dev-shm-usage", "--no-first-run", f"--remote-debugging-port={port}", "--user-data-dir=" + prof, "--accept-lang=nl-BE", "about:blank"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
try:
    for _ in range(400):
        try: tabs = json.load(urllib.request.urlopen(f"http://127.0.0.1:{port}/json", timeout=2)); break
        except OSError: time.sleep(0.4)
    p = Page(next(t for t in tabs if t["type"] == "page")["webSocketDebuggerUrl"])
    for d in ("Page", "Runtime", "Log"): p.call(d + ".enable")
    p.size(1280, 860); p.go(URL + "/thinclient/")
    check("asks for a login", p.until("document.querySelector('.gate button')"), p.js("document.body.innerText")); p.picture("1-login")
    p.click("Aanmelden")
    check("openHAB's own login page", p.until("location.pathname === '/auth' && document.querySelector('input[name=username]')"), p.js("location.href"))
    p.js(f"document.querySelector('input[name=username]').value={json.dumps(USER)}; document.querySelector('input[name=password]').value={json.dumps(PASSWORD)}; document.querySelector('form').submit()")
    check("logged in, back on the page", p.until("location.pathname === '/thinclient/index.html' && document.querySelector('body.in')"), p.js("location.href + document.body.innerText"))
    if os.environ.get("LIST"):  # after start_list_test.py: a PC that still starts from the other server
        row = "[...document.querySelectorAll('#list .pc')].find(r => r.querySelector('.c-name').textContent === " + json.dumps(os.environ["LIST"]) + ")"
        check("the list says that it still starts from the other server", p.until(row + "?.innerText.includes('Andere server')"), p.js("document.body.innerText")); p.press(row)
        check("so do its properties", p.until("document.querySelector('#side .name').textContent === " + json.dumps(os.environ["LIST"]) + " && document.querySelector('#side').innerText.includes('Start nog van de andere server')")); p.picture("list-1")
        p.click("Van hier laten starten", "document.querySelector('#side')"); check("asks first", p.until("document.querySelector('#ask[open]')")); p.picture("list-2"); p.click("Van hier laten starten", "document.querySelector('#ask')")
        check("and then it starts from here", p.until("!" + row + ".innerText.includes('Andere server') && !document.querySelector('#side').innerText.includes('Start nog van')"), p.js(row + ".innerText")); p.picture("list-3")
        print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
    if os.environ.get("PLACES"):  # the tab Screens; the test itself plays a PC with a 21 inch 4K screen and two ordinary ones
        import re, threading
        label, mac = os.environ["PLACES"].rsplit(" ", 1); http = lambda path, d=None, h={}: json.loads(b) if (b := urllib.request.urlopen(urllib.request.Request(URL + path, data=d and json.dumps(d).encode(), headers=h), timeout=9).read())[:1] == b"{" else b.decode()
        token = {"Content-Type": "application/json", "X-Start-Token": re.search(r"nn\.token=(\S+)", http(f"/thinclient-boot/boot.ipxe?mac={mac.replace(':', '-')}&model=iMac18,2&serial=1&n=0"))[1]}
        few = ["1920x1080", "1600x900", "1280x720"]; mon = lambda n, i, name, mm, best, x, w, h: {"n": n, "id": i, "name": name, "mm": mm, "best": best, "modes": [best] + few, "on": True, "main": n == 1, "mode": best, "scale": 100, "rotate": "normal", "x": x, "y": 0, "w": w, "h": h}
        report = {"state": "login", "screens": "3", "model": "Apple iMac18,2", "uptime": 60, "load": 5, "memory": 20, "hw": {"bios": "529", "net": "tg3 +", "sleep": "deep", "sound": "HDA Intel PCH", "camera": "FaceTime HD Camera", "reader": False, "graphics": "amdgpu"}, "sleepTest": {"at": 1.79e12, "slept": 48, "by": "network"},
                  "monitors": [mon(1, "DP-1", "LS27D300G", [598, 336], "1920x1080", 0, 1920, 1080), mon(2, "DP-2", "LS27D300G", [598, 336], "1920x1080", 1920, 1920, 1080), mon(3, "eDP-1", "iMac", [475, 267], "4096x2304", 3840, 2048, 1152)]}
        tell = lambda: http("/thinclient-boot/report?mac=" + mac, report, token); tell()
        threading.Thread(target=lambda: [(time.sleep(10), tell()) for _ in range(12)], daemon=True).start()
        row = "[...document.querySelectorAll('#list .pc')].find(r => r.querySelector('.c-name').textContent === " + json.dumps(label) + ")"; side = "document.querySelector('#side')"
        p.until(row); p.press(row); check("hardware and the sleep test under Status", p.until(side + ".innerText.includes('tg3 (wekken aan, deep)') && " + side + ".innerText.includes('wakker door het netwerk na 48 s')"), p.js(side + ".innerText")); p.picture("places-0")
        p.click("Schermen", side); check("three screens, and every button fits", p.until("document.querySelectorAll('.scr').length === 3 && [...document.querySelectorAll('#side button')].every(b => b.getBoundingClientRect().right <= innerWidth)"), p.js(side + ".innerText")); time.sleep(.4); p.picture("places-1")
        box = lambda n: p.js(f"(r => [r.x, r.y, r.width, r.height])([...document.querySelectorAll('.scr')].find(b => b.querySelector('b').textContent === '{n}').getBoundingClientRect())")
        def drag(n, x, y):
            a = box(n); a = (a[0] + a[2] / 2, a[1] + a[3] / 2); m = lambda t, x, y: p.call("Input.dispatchMouseEvent", type=t, x=x, y=y, button="left", buttons=0 if t == "mouseReleased" else 1, clickCount=1)
            m("mousePressed", *a); [m("mouseMoved", a[0] + (x - a[0]) * i / 6, a[1] + (y - a[1]) * i / 6) for i in range(1, 7)]; m("mouseReleased", x, y); time.sleep(.3)
        one = box(1); drag(3, one[0] + one[2] - 4, one[1] + one[3] / 2); order = lambda: [n for _, n in sorted((box(n)[0], n) for n in (1, 2, 3))]
        drag(3, box(1)[0] - 30, one[1] + 20) if order()[0] != 3 else None; check("the third one dragged to the left of the first", order()[0] == 3, [box(n) for n in (1, 2, 3)])
        far = box(2); drag(2, box(3)[0] - 40, far[1] + far[3] / 2); check("and the second one left of that", order() == [2, 3, 1], [box(n) for n in (1, 2, 3)]); p.picture("places-2")
        p.press("[...document.querySelectorAll('.scr')].find(b => b.querySelector('b').textContent === '3')"); time.sleep(.2); check("chosen by a click", p.until("document.querySelector('#screensForm h3').textContent.includes('Scherm 3')".replace("#screensForm", "#side form"))); p.js("[...document.querySelectorAll('#side form .tick')].find(l => l.textContent.startsWith('Hoofdscherm')).querySelector('input').click()"); time.sleep(.2)
        pick = lambda word, v: p.js(f"(s => {{ s.value = {json.dumps(v)}; s.dispatchEvent(new Event('change', {{bubbles: true}})); }})([...document.querySelectorAll('#side form .field')].find(f => f.innerText.startsWith({json.dumps(word)})).querySelector('select'))")
        p.press("[...document.querySelectorAll('.scr')].find(b => b.querySelector('b').textContent === '1')"); time.sleep(.2); pick("Draaien", "left"); time.sleep(.2); b = box(1); check("turned: higher than wide", b[3] > b[2], b); pick("Grootte", "125"); time.sleep(.2); check("no text falls outside its box", p.js("[...document.querySelectorAll('.scr')].every(b => b.scrollHeight <= b.clientHeight + 1)")); check("125 %", p.js(side + ".innerText").count("864×1536"), p.js("document.querySelector('.board').innerText")); p.picture("places-3")
        p.click("Opslaan en toepassen", side); check("saved, and honest that the PC did not answer", p.until("document.querySelector('#toast').textContent.includes('Opgeslagen')"), p.js(side + ".innerText + document.querySelector('#toast').textContent"))
        got = json.loads(http("/thinclient-boot/settings?mac=" + mac, None, token)["layout"]); by = {s["id"]: s for s in got}; print("     ", got)
        check("the PC gets exactly that", by["eDP-1"]["main"] and by["DP-1"]["rotate"] == "left" and by["DP-1"]["scale"] == 125 and by["DP-2"]["x"] == 0 and by["eDP-1"]["x"] == 1920 and by["DP-1"]["x"] == 1920 + 2048 and "scale" not in by["eDP-1"], got)
        time.sleep(1); p.js("document.querySelector('.scr').focus()"); p.call("Input.dispatchKeyEvent", type="keyDown", key="ArrowDown", code="ArrowDown", windowsVirtualKeyCode=40); time.sleep(.3); check("with the arrow keys too", p.js("!document.querySelector('#side .primary').disabled")); p.click("Annuleren", side); time.sleep(.5); check("cancel brings back what was saved", order() == [2, 3, 1])
        p.press("[...document.querySelectorAll('.scr')].find(b => b.querySelector('b').textContent === '2')"); time.sleep(.2); p.js("[...document.querySelectorAll('#side form .tick')].find(l => l.textContent.startsWith('Dit scherm')).querySelector('input').click()"); check("one switched off: it goes from the board and stays reachable", p.until("document.querySelectorAll('.scr').length === 2 && " + side + ".innerText.includes('Niet gebruikt')")); p.picture("places-4"); p.click("Annuleren", side)
        p.size(390, 800, True); time.sleep(.5); check("fits on a phone", p.js("document.documentElement.scrollWidth <= innerWidth && document.querySelectorAll('.scr').length === 3")); p.picture("places-5"); p.size(1280, 860)
        p.click("Automatisch", side); p.until("document.querySelector('#ask[open]')"); p.click("Automatisch", "document.querySelector('#ask')"); end = time.time() + 12
        def layout():
            try: return http("/thinclient-boot/settings?mac=" + mac, None, token)["layout"]
            except urllib.error.HTTPError: return "refused"  # right after a change, for a moment; a PC asks again too
        while (left := layout()) and time.time() < end: time.sleep(.3)
        check("automatic again", not left and p.until("document.querySelectorAll('.scr').length === 3 && !document.querySelector('#ask[open]')"), left + p.js(side + ".innerText + document.querySelector('#toast').textContent")); p.picture("places-6")
        log = [l for l in p.log if "favicon" not in l and "/action" not in l]; check("no errors in the browser", not log, log); print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
    if os.environ.get("BLUETOOTH"):  # the tab Bluetooth; the test itself plays the PC
        import re
        label, mac = os.environ["BLUETOOTH"].rsplit(" ", 1); side = "document.querySelector('#side')"; row = "[...document.querySelectorAll('#list .pc')].find(r => r.querySelector('.c-name').textContent === " + json.dumps(label) + ")"
        send = lambda path, d=None, h={}: urllib.request.urlopen(urllib.request.Request(URL + path, data=d and json.dumps(d).encode(), headers=h), timeout=9).read().decode()
        token = {"Content-Type": "application/json", "X-Start-Token": re.search(r"nn\.token=(\S+)", send(f"/thinclient-boot/boot.ipxe?mac={mac.replace(':', '-')}&model=NUC&serial=1&n=0"))[1]}
        tell = lambda **b: send("/thinclient-boot/report?mac=" + mac, {"state": "login", "hostKey": "ecdsa-sha2-nistp256 AAAA", "screens": "1", "model": "NUC", "uptime": 60, "load": 5, "memory": 20, "hw": {"net": "igc +", "sound": "HDA", "camera": "", "reader": False, "graphics": "i915"}, **({} if b.get("old") else {"bluetooth": b})}, token)
        says = lambda *t: p.until(" && ".join(side + ".innerText.includes(" + json.dumps(x) + ")" for x in t)); seen = lambda: p.js(side + ".innerText")
        mouse = {"address": "F0:F1:F2:F3:F4:01", "name": "MX <b>Test</b>", "kind": "mouse", "connected": True, "battery": 80}; head = {"address": "00:AA:01:02:00:02", "name": "Zone Test", "kind": "headset", "connected": False}
        tell(old=True); p.until(row); p.press(row); p.until(side + ".innerText.includes('NUC')"); p.click("Bluetooth", side); check("an image from before Bluetooth: says so", says("vorige image"), seen())
        check("five tabs fit", p.js("(t => t.length === 5 && t.every(b => b.getBoundingClientRect().right <= innerWidth && b.scrollWidth <= b.clientWidth + 1))([...document.querySelectorAll('#side .prop-tabs button')])")); p.picture("bt-0")
        tell(adapter=""); check("no Bluetooth in the PC: says so", says("heeft geen Bluetooth", "USB-ontvanger"), seen()); p.picture("bt-1")
        tell(adapter="Intel", on=True, searching=False, devices=[], found=[]); check("nothing paired yet, and how to", says("Nog niets", "koppelstand"), seen())
        p.click("Zoeken", side); check("honest when the PC does not answer", p.until("document.querySelector('#toast').textContent.trim() !== ''")); print("     ", p.js("document.querySelector('#toast').textContent"))
        tell(adapter="Intel", on=True, searching=True, devices=[head], found=[mouse]); check("searching, with what was found", says("Zoekt", "MX <b>Test</b>", "Zone Test", "Muis", "Headset", "Koppelen", "Verbinden", "Stoppen"), seen()); check("a name is never HTML", not p.js("[...document.querySelectorAll('#side b')].some(b => b.textContent === 'Test')")); p.picture("bt-2")
        tell(adapter="Intel", on=True, searching=False, devices=[], found=[mouse], note={"what": "code", "name": "Keys", "code": "012345"}); check("the code for a keyboard, and nothing else can be pressed", says("Typ op Keys: 012345") and p.js("[...document.querySelectorAll('#side .bluetooth button')].every(b => b.disabled)"), seen())
        tell(adapter="Intel", on=True, searching=False, devices=[mouse, head], found=[]); check("paired, connected, battery", says("80", "verbonden"), seen()); p.picture("bt-3")
        p.press("[...document.querySelectorAll('#side .devices button')].find(b => b.textContent === 'Verwijderen')"); check("asks before removing", p.until("document.querySelector('#ask[open]')?.innerText.includes('MX <b>Test</b>')")); p.picture("bt-4"); p.click("Annuleren", "document.querySelector('#ask')")
        p.click("Status", side); check("Status says that there is Bluetooth", p.until(side + ".innerText.includes('Bluetooth') && " + side + ".innerText.includes('Intel')"), seen()); p.click("Bluetooth", side)
        p.size(390, 800, True); time.sleep(.5); check("fits on a phone", p.js("document.documentElement.scrollWidth <= innerWidth && [...document.querySelectorAll('#side button')].every(b => b.getBoundingClientRect().right <= innerWidth)")); p.picture("bt-5"); p.size(1280, 860)
        log = [l for l in p.log if "favicon" not in l and "/action" not in l]; check("no errors in the browser", not log, log); print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
    if os.environ.get("SCREEN"):  # only the screen of a PC that is really on (see pc_start.sh), at its login window
        row = "[...document.querySelectorAll('#list .pc')].find(r => r.querySelector('.c-name').textContent === " + json.dumps(os.environ["SCREEN"]) + ")"
        # how much of the picture is openHAB's orange, and how many colours there are
        seen = """(() => { const c = document.querySelector('#view canvas'); if (!c || !c.width) return [0, 0]; const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data, all = new Set(); let o = 0;
          for (let i = 0; i < d.length; i += 4 * 7) { all.add(d[i] << 16 | d[i + 1] << 8 | d[i + 2]); if (d[i] > 210 && d[i + 1] > 50 && d[i + 1] < 100 && d[i + 2] < 50) o++; } return [o, all.size]; })()"""
        p.until(row); p.press(row); p.until("!document.querySelector('[data-tool=screen]').disabled"); p.click("Scherm")
        if os.environ.get("OLD"):  # the caller gave the PC the nn-thin of an image from before the screen
            check("a PC with the previous image says so", p.until("document.querySelector('#screen .gone')?.innerText.includes('vorige image')"), p.js("document.querySelector('#screen').innerText")); p.picture("screen-old"); print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
        check("the PC's screen appears", p.until("(s => s[0] > 300 && s[1] > 20)(" + seen + ")"), p.js(seen + " + document.querySelector('#screen').innerText")); time.sleep(1); p.picture("screen-1")
        check("the whole screen fits in the window", p.js("(r => r.width <= innerWidth && r.bottom <= innerHeight && r.width > 300)(document.querySelector('#view canvas').getBoundingClientRect())"))
        def key(t): p.call("Input.dispatchKeyEvent", type="keyDown", key=t, code="Key" + t.upper(), text=t, windowsVirtualKeyCode=ord(t.upper())); p.call("Input.dispatchKeyEvent", type="keyUp", key=t, code="Key" + t.upper(), windowsVirtualKeyCode=ord(t.upper()))
        # the middle of the PC's field "user" (1280 x 800, see view-login.png): a click there and typing
        field = p.js("(r => [r.x + r.width * .5, r.y + r.height * 489 / 800])(document.querySelector('#view canvas').getBoundingClientRect())")
        def touch():
            for t in ("mouseMoved", "mousePressed", "mouseReleased"): p.call("Input.dispatchMouseEvent", type=t, x=field[0], y=field[1], button="left", clickCount=1)
        before = p.js(seen); touch(); [key(t) for t in "weg"]; time.sleep(1.5)
        check("only watching: mouse and keys do nothing", p.js("document.querySelector('#screen button[aria-pressed]').getAttribute('aria-pressed')") == "false"); p.picture("screen-2")
        p.click("Muis en toetsenbord overnemen"); touch(); time.sleep(.5); [key(t) for t in "kees"]; time.sleep(1.5); p.picture("screen-3")
        time.sleep(12); check("stays open while nothing happens", p.js("document.querySelector('#screen .gone').hidden && !document.querySelector('#screen button[aria-pressed]').disabled"), p.js("document.querySelector('#screen').innerText"))
        p.press("document.querySelector('#screen [title=Sluiten]')"); check("closes, and the page works again", p.until("document.querySelector('#screen').hidden && !document.querySelector('main').inert"))
        p.log = [l for l in p.log if "favicon" not in l and "secure context" not in l]; check("no errors in the browser", not p.log, p.log); print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
    if os.environ.get("PC"):  # only the SSH window, to a PC that is really on (see pc_start.sh)
        row = "[...document.querySelectorAll('#list .pc')].find(r => r.querySelector('.c-name').textContent === " + json.dumps(os.environ["PC"]) + ")"
        text = "[...document.querySelectorAll('#term .xterm-rows > div')].map(r => r.textContent).join('\\n')"
        p.until(row); p.press(row); p.until("!document.querySelector('[data-tool=shell]').disabled"); p.click("SSH")
        check("SSH window opens with a prompt", p.until(text + ".includes('#')"), p.js("document.querySelector('#shell').innerText"))
        for c in "echo $((6*7))-é; stty size": p.call("Input.insertText", text=c)
        # what a real keyboard gives: the key, then its character
        for t in ({"type": "rawKeyDown"}, {"type": "char", "text": chr(13)}, {"type": "keyUp"}): p.call("Input.dispatchKeyEvent", key="Enter", code="Enter", windowsVirtualKeyCode=13, **t)
        check("typing works", p.until(text + ".includes('42-é')"), p.js(text))
        check("the window's size is known on the PC", p.until("(() => { const m = " + text + ".match(/^(\\d+) (\\d+)\\s*$/m); return m && +m[1] > 8 && +m[2] > 60; })()"), p.js(text)); p.picture("ssh-1")
        time.sleep(13); p.call("Input.insertText", text="uptime"); check("stays open while nothing happens", p.until(text + ".includes('uptime')", 4))
        p.js("(() => { const i = document.querySelector('#shell form input'); i.value = 'uname -s; exit 3'; i.form.requestSubmit(); })()")
        check("one command with its result", p.until("(o => o.includes('Linux') && o.includes('3'))(document.querySelector('pre.out').textContent)"), p.js("document.querySelector('#shell').innerText")); p.picture("ssh-2")
        p.press("document.querySelector('#shell [title=Sluiten]')"); check("closes", p.until("document.querySelector('#shell').hidden"))
        p.log = [l for l in p.log if "favicon" not in l]; check("no errors in the browser", not p.log, p.log); print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
    side = "document.querySelector('#side')"; row = "document.querySelector('#list .pc')"
    p.until("document.querySelector('#list .gate button')"); p.picture("2-first-time")
    p.click("Opstartserver instellen", "document.querySelector('#list')")
    check("server form offers openHAB's addresses", p.until("document.querySelector('#serverForm select option')")); p.picture("3-server")
    p.click("Opslaan"); check("server on", p.until("document.querySelector('#server').innerText.includes('Opstartserver aan')"), p.js("document.body.innerText"))
    p.click_link("Pc's"); check("nothing there: says what to do", p.until("document.querySelector('#list .empty')"))
    p.js("fetch('/thinclient-boot/boot.ipxe?mac=02-00-00-aa-bb-07&model=Intel%20CORA1&serial=1&n=0')")
    check("a new PC appears by itself", p.until("document.querySelector('.newpc')")); p.press("document.querySelector('.newpc')")
    check("form with its MAC address", p.until("document.querySelector('#clientForm [name=mac]')?.value === '02:00:00:aa:bb:07'")); p.picture("4-new-pc")
    name = "Bureau <b>Jan</b> & \"co\""
    p.fill("label", name); p.fill("rdpHost", "192.0.2.20"); p.fill("user", "jan"); time.sleep(3.5)
    check("what you type stays while the page refreshes", p.js("document.querySelector('[name=user]').value") == "jan"); p.picture("5-add")
    p.click("Toevoegen", side); check("added", p.until("document.querySelectorAll('#list .pc').length === 1 && !document.querySelector('#clientForm')"), p.js("document.body.innerText"))
    check("a name is never HTML", p.js(row + ".querySelector('.c-name').textContent") == name and p.js("document.querySelector('#side .name').textContent") == name and not p.js("document.querySelectorAll('#list b, #side b').length"))
    check("a PC that is off can only be switched on", p.js("[...document.querySelectorAll('#tools .tool')].map(b => b.dataset.tool + !b.disabled).join()") == "addtrue,waketrue,rebootfalse,shutdownfalse,reconnectfalse,messagefalse,screenfalse,shellfalse", p.js("[...document.querySelectorAll('#tools .tool')].map(b => b.dataset.tool + !b.disabled).join()"))
    p.js("""(async () => { const t = await (await fetch('/thinclient-boot/boot.ipxe?mac=02-00-00-aa-bb-07&model=NUC&serial=1&n=0')).text(); window.tk = (t.match(/nn\\.token=(\\S+)/) || [])[1];
      window.rep = s => fetch('/thinclient-boot/report?mac=02-00-00-aa-bb-07', {method: 'POST', headers: {'X-Start-Token': tk}, body: JSON.stringify({hostKey: 'ecdsa-sha2-nistp256 AAAA', uptime: 5000, load: 7, memory: 21, temperature: 48, screens: '2', model: 'Intel CORA1TNHi5', image: 'test', ...s})}); })()""")
    p.until("window.rep"); p.js("rep({state: 'connected'}).then(r => r.status)")
    check("shows the state", p.until(row + ".innerText.includes('Verbonden') && " + side + ".innerText.includes('Verbonden')"), p.js(row + ".innerText")); p.picture("6-connected")
    check("the status bar counts", "verbonden: 1" in p.js("document.querySelector('#status').innerText"))
    p.click("Uitzetten"); check("asks before shutting down", p.until("document.querySelector('#ask[open]')")); p.picture("7-ask"); p.click("Annuleren", "document.querySelector('#ask')")
    table = "document.querySelector('#windows-view')"
    p.click_link("Windows-pc's"); check("tab with the Windows PCs", p.until(table + ".innerText.includes('Windows-pc toevoegen')")); 
    for n, a, u in (("Bureau", "192.0.2.20", "jan"), ("Tweede", "192.0.2.21", "piet p")):
        p.click("Windows-pc toevoegen", table)
        p.js(f"(() => {{ const i = [...{table}.querySelectorAll('tbody tr')].pop().querySelectorAll('input'); {json.dumps([n, a, u])}.forEach((v, k) => {{ i[k].value = v; i[k].dispatchEvent(new Event('input', {{bubbles: true}})); }}); }})()")
    p.click("Opslaan", table); check("saved, with whose own one it is", p.until(table + ".querySelectorAll('tbody tr').length === 2 && " + table + ".querySelector('tbody .by').textContent.includes('Bureau <b>') && " + table + ".querySelector('.sheet-foot [type=submit]').disabled"), p.js(table + ".innerText"))
    p.js("rep({state: 'connected', windows: 'Tweede'})"); check("and who uses it now", p.until("[..." + table + ".querySelectorAll('tbody tr')][1].innerText.includes('Bureau <b>')"), p.js(table + ".innerText")); p.picture("12-windows")
    p.js(f"[...{table}.querySelectorAll('tbody tr')][1].querySelector('button').click()"); check("taken off the list, not saved yet", p.js(table + ".querySelectorAll('tbody tr').length") == 1); p.click("Annuleren", table); check("cancel brings it back", p.until(table + ".querySelectorAll('tbody tr').length === 2"))
    p.click_link("Pc's"); check("the list shows the Windows PC that is used", p.until(row + "?.querySelector('.c-windows').textContent === 'Tweede' && " + side + ".innerText.includes('Nu verbonden met')"), p.js(side + ".innerText"))
    p.js("rep({state: 'login', detail: 'idle'})"); check("nobody there is not a problem", p.until(row + ".innerText.includes('Aanmeldscherm')") and not p.js("!!document.querySelector('#side .problem')"))
    p.js("rep({state: 'asleep'})"); check("asleep: can only be switched on", p.until(row + ".innerText.includes('Slaapt')") and p.until("!document.querySelector('[data-tool=wake]').disabled && document.querySelector('[data-tool=reboot]').disabled")); p.picture("13-asleep")
    p.js("rep({state: 'login', detail: 'login-failed'})"); check("says what is wrong", p.until("document.querySelector('#side .problem')?.innerText.includes('wachtwoord klopt niet')"))
    p.click("Instellingen", side); check("nothing to save yet", p.until("document.querySelector('#clientForm')") and p.js("[...document.querySelectorAll('.sheet-foot button')].pop().disabled")); p.js("document.querySelector('details').open = true")
    wanted = "label mac windowsPc rdpHost user password autoLogin chooseWindows screens keyboard language screenOffMinutes loginAfterScreenOff sleepMinutes sound microphone camera usbDrives cardReader clipboard rdpPort domain resolution extraOptions".split()
    check("every setting is there, and no stray text", p.js("[...document.querySelectorAll('#clientForm [name]')].map(i => i.name).join(' ')") == " ".join(wanted) and "[object" not in p.js("document.body.innerText"), p.js("[...document.querySelectorAll('#clientForm [name]')].map(i => i.name).join(' ')"))
    check("its own Windows PC is chosen in the list", p.js("document.querySelector('[name=windowsPc]').selectedOptions[0].textContent").startswith("Bureau") and p.js("document.querySelector('[name=rdpHost]').closest('.field').hidden"))
    p.js("(() => { const s = document.querySelector('[name=windowsPc]'); s.value = '192.0.2.21'; s.dispatchEvent(new Event('change', {bubbles: true})); })()"); check("another one brings its user", p.js("document.querySelector('[name=user]').value + document.querySelector('[name=rdpHost]').value") == "piet p192.0.2.21")
    p.js("(() => { const s = document.querySelector('[name=windowsPc]'); s.value = ''; s.dispatchEvent(new Event('change', {bubbles: true})); })()"); check("or any other address", not p.js("document.querySelector('[name=rdpHost]').closest('.field').hidden"))
    p.fill("camera", False); p.fill("password", "x1"); p.picture("8-edit")
    p.click_link("Logboek"); check("asks before throwing changes away", p.until("document.querySelector('#ask[open]')")); p.click("Annuleren", "document.querySelector('#ask')"); check("and keeps them", p.js("document.querySelector('[name=rdpHost]').value") == "192.0.2.21")
    p.click("Opslaan", side); check("edited", p.until(row + ".querySelector('.c-windows').textContent === 'Tweede'"), p.js(row + ".innerText"))
    check("saved password is not shown, only that it is there", p.until("document.querySelector('[name=password]').value === '' && document.querySelector('#clientForm').innerText.includes('Bewaard')"))
    p.click("Verloop", side); check("history of this PC", p.until("document.querySelector('#side .events')?.innerText.includes('is verbonden met Windows')"))
    p.click_link("Logboek"); check("the log", p.until("!document.querySelector('#log-view').hidden && document.querySelector('#log-view').innerText.includes('nieuwe pc gezien')")); p.picture("11-log"); p.click_link("Pc's")
    p.js("(() => { const f = document.querySelector('#find'); f.value = 'zzz'; f.dispatchEvent(new Event('input')); })()"); check("find", p.until("!document.querySelector('#list .pc')")); p.js("(() => { const f = document.querySelector('#find'); f.value = '0.2.21'; f.dispatchEvent(new Event('input')); })()"); check("finds it by its address", p.until("document.querySelector('#list .pc')"))
    p.size(390, 800, True); p.picture("9-phone"); check("no sideways scrolling on a phone", p.js("document.documentElement.scrollWidth <= innerWidth"), p.js("document.documentElement.scrollWidth")); p.size(1280, 860)
    p.click("Donker", "document.querySelector('#theme')"); check("dark by choice", p.js("document.documentElement.dataset.theme") == "dark"); p.click("Auto", "document.querySelector('#theme')")
    p.js("localStorage.setItem('openhab.ui:theme.dark', 'dark'); localStorage.setItem('openhab.ui:language', 'fr')"); p.go(URL + "/thinclient/index.html")
    check("still logged in after a reload, French, dark like openHAB", p.until("document.querySelector('#list .pc') && document.body.innerText.includes('Réglages') && document.documentElement.dataset.theme === 'dark'"), p.js("document.body.innerText")); p.picture("10-dark-french")
    p.js("localStorage.setItem('openhab.ui:language', 'nl')"); p.go(URL + "/thinclient/index.html"); p.until(row)
    p.click("Instellingen", side); p.until("document.querySelector('#clientForm')"); p.click("Verwijderen", side); p.until("document.querySelector('#ask[open]')"); p.click("Verwijderen", "document.querySelector('#ask')")
    check("deleted", p.until("!document.querySelector('#list .pc') && !document.querySelector('dialog[open]')"), p.js("document.body.innerText"))
    log = [l for l in p.log if "favicon" not in l]; check("no errors in the browser", not log, log)
finally:
    chrome.kill(); chrome.wait()
print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
