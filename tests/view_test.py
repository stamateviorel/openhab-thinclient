#!/usr/bin/env python3
"""The PC's side of watching a screen, with the image running as in pc_start.sh: ./view_test.py <container> [folder for pictures]
Speaks VNC with `nn-thin view` over standard input and output, exactly as openHAB does over SSH."""
import os, struct, subprocess, sys, time
BOX, OUT = sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None; bad = 0
def box(c): return subprocess.run(["docker", "exec", BOX, "chroot", "/w/root", "sh", "-c", c], capture_output=True, text=True).stdout.strip()
def check(name, ok, info=""):
    global bad
    bad += not ok; print("ok  " if ok else "FAIL", name, "" if ok else info, flush=True)
def until(f, s=8):
    end = time.time() + s
    while time.time() < end:
        if f(): return True
        time.sleep(0.2)
    return False
def open_(): return subprocess.Popen(["docker", "exec", "-i", BOX, "chroot", "/w/root", "/usr/local/bin/nn-thin", "view"], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
def take(p, n):
    d = b""
    while len(d) < n:
        x = p.stdout.read(n - len(d))
        if not x: raise EOFError(d)
        d += x
    return d
def send(p, d): p.stdin.write(d); p.stdin.flush()
def start(p):
    v = take(p, 12); send(p, v); n = take(p, 1)[0]; kinds = take(p, n); send(p, b"\1"); r = take(p, 4); send(p, b"\1"); w, h = struct.unpack(">HH", take(p, 4)); take(p, 16); take(p, struct.unpack(">I", take(p, 4))[0]); return v, kinds, r, w, h
def picture(p, w, h):
    send(p, b"\0\0\0\0" + struct.pack(">BBBBHHHBBBxxx", 32, 24, 0, 1, 255, 255, 255, 16, 8, 0) + b"\2\0" + struct.pack(">Hi", 1, 0) + b"\3\0" + struct.pack(">HHHH", 0, 0, w, h)); got = 0; colours = set()
    while got < w * h:
        k = take(p, 1)[0]
        if k != 0: continue
        for _ in range(struct.unpack(">xH", take(p, 3))[0]):
            x, y, a, b, e = struct.unpack(">HHHHi", take(p, 12))
            if e == 0: d = take(p, a * b * 4); got += a * b; colours |= {d[i:i + 3] for i in range(0, len(d), 4 * 97)}
    return len(colours)
strip = lambda: box("DISPLAY=:0 xwininfo -root -tree | grep -c 'Thinclient-strip'") not in ("", "0")
shot = lambda n: OUT and (box("DISPLAY=:0 import -window root /tmp/v.png"), open(os.path.join(OUT, n), "wb").write(subprocess.run(["docker", "exec", BOX, "cat", "/w/root/tmp/v.png"], capture_output=True).stdout))
ports = lambda: box("cat /proc/net/tcp /proc/net/tcp6 | awk '$4==\"0A\"{print $2}' | sort -u")
before = ports(); check("nobody watches: nothing on the screen, no screen server", not strip() and not box("pgrep X0tigervnc"))
a = open_(); v, kinds, r, w, h = start(a); check("the PC shares its screen", v.startswith(b"RFB 003") and r == b"\0\0\0\0", (v, kinds, r)); print("     ", w, "x", h)
check("a real picture", picture(a, w, h) > 3); check("whoever sits there sees it", until(strip)); time.sleep(0.5); shot("view-login.png")
check("no open port for it", ports() == before, ports()); check("the screen server is not root", box("ps -o user= -C X0tigervnc") == "thin", box("ps -o user= -C X0tigervnc"))
b = open_(); start(b); check("a second one can watch too", picture(b, w, h) > 3); b.stdin.close(); check("one leaves, the other stays", until(lambda: box("pgrep -c X0tigervnc") == "1") and strip() and picture(a, w, h) > 3)
send(a, struct.pack(">BBHH", 5, 0, w // 2, h // 2)); check("the mouse follows", until(lambda: f"x:{w // 2} y:{h // 2}" in box("DISPLAY=:0 xdotool getmouselocation")))
a.stdin.close(); check("closed: the strip and the screen server are gone", until(lambda: not strip() and not box("pgrep X0tigervnc") and not box("ls /run/thinclient/session | grep view")), box("pgrep -af 'view|X0tiger'; ls /run/thinclient/session"))
c = open_(); start(c); until(strip); box("pkill -9 -f '[t]hinclient/view'"); check("also when it is cut off", until(lambda: not strip() and not box("pgrep X0tigervnc"), 16), box("pgrep -af X0tiger"))
# over Windows (the blue screen of pc_start.sh), full screen: somebody who was already watching, and somebody who comes later
top = lambda: box("DISPLAY=:0 import -window root -crop 1x1+640+3 -depth 8 txt:- | tail -1 | grep -o '#[0-9A-F]*'"); below = lambda: box("DISPLAY=:0 import -window root -crop 1x1+640+500 -depth 8 txt:- | tail -1 | grep -o '#[0-9A-F]*'")
blue = lambda c: c[:2] == "#0" and c[3:5] == "64"  # RDP packs the colours a little
box("pkill xfreerdp3; pkill -f '[t]hinclient/window'"); time.sleep(4); d = open_(); start(d); until(strip); time.sleep(1); box("DISPLAY=:0 xdotool type --delay 20 geheim1; DISPLAY=:0 xdotool key Return")
check("Windows full screen, with somebody watching: the strip is above it", until(lambda: blue(below()) and top().startswith("#2B333B"), 25), (below(), top())); shot("view-windows.png")
d.stdin.close(); check("nobody watches: only Windows", until(lambda: blue(top())), top()); d = open_(); start(d); check("somebody comes later: seen as well", until(lambda: top().startswith("#2B333B")), top())
box("DISPLAY=:0 xdotool mousemove 640 600"); d.stdin.close(); until(lambda: not strip()); check("Windows stayed connected", box("pgrep -c xfreerdp3") == "1")
print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
