#!/usr/bin/env python3
"""What a starting PC does on the network, from a machine next to openHAB: ./pxe_test.py <openHAB address> <known mac> [mac to leave alone]
Run as root (port 68). Checks above all that ordinary computers asking for an address get NO answer."""
import hashlib, os, socket, struct, sys, time, urllib.request
SERVER, KNOWN = sys.argv[1], sys.argv[2]; ALONE = sys.argv[3] if len(sys.argv) > 3 else None
bad = 0
def check(name, ok, info=""):
    global bad
    bad += not ok; print("ok  " if ok else "FAIL", name, "" if ok else info, flush=True)
def ask(mac, options, port=67, kind=1, wait=2.0, to="255.255.255.255", mine="0.0.0.0", back=68):
    m = bytes.fromhex(mac.replace(":", "")); xid = os.urandom(4)
    p = struct.pack(">BBBB4sHH4s4s4s4s16s192x", 1, 1, 6, 0, xid, 0, 0 if back != 68 or mine != "0.0.0.0" else 0x8000, socket.inet_aton(mine), b"\0" * 4, b"\0" * 4, b"\0" * 4, m) + b"\x63\x82\x53\x63" + bytes([53, 1, kind])
    for c, v in options: p += bytes([c, len(v)]) + v
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("", back)); s.sendto(p + b"\xff", (to, port)); end = time.time() + wait
    try:
        while time.time() < end:
            s.settimeout(max(0.05, end - time.time()))
            try: d, who = s.recvfrom(2048)
            except socket.timeout: break
            if d[0] == 2 and d[4:8] == xid and who[0] == SERVER:
                o, i = {}, 240
                while i < len(d) and d[i] != 255:
                    if d[i] == 0: i += 1; continue
                    o[d[i]] = d[i + 2:i + 2 + d[i + 1]]; i += 2 + d[i + 1]
                return {"yiaddr": socket.inet_ntoa(d[16:20]), "next": socket.inet_ntoa(d[20:24]), "file": (o.get(67) or d[108:236]).split(b"\0")[0].decode(), "o": o}
    finally: s.close()
def tftp(name, blksize=1432):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.settimeout(3)
    s.sendto(b"\0\1" + name.encode() + b"\0octet\0blksize\0" + str(blksize).encode() + b"\0tsize\0" + b"0\0", (SERVER, 69)); out, size, n = b"", None, 1
    while True:
        d, a = s.recvfrom(65536); op = d[1]
        if op == 5: return None, d[4:-1].decode()
        if op == 6: size = dict(zip(*[iter(d[2:].split(b"\0"))] * 2)).get(b"tsize"); s.sendto(b"\0\4\0\0", a); continue
        if struct.unpack(">H", d[2:4])[0] == n & 65535: out += d[4:]; n += 1
        s.sendto(b"\0\4" + d[2:4], a)
        if len(d) - 4 < blksize: return out, int(size) if size else None
pxe = lambda arch: [(60, b"PXEClient:Arch:%05d:UNDI:003016" % arch), (93, struct.pack(">H", arch)), (94, b"\1\3\x10"), (97, b"\0" + b"\1" * 16), (55, bytes([1, 3, 43, 60, 66, 67]))]
check("an ordinary PC asking for an address gets no answer", ask("02:00:00:00:99:01", [(60, b"MSFT 5.0"), (55, b"\1\3\6")]) is None)
check("nor one that says nothing about itself", ask(KNOWN, [(55, b"\1\3\6")]) is None)
check("nor the thin client's own Linux", ask(KNOWN, [(60, b"systemd-networkd"), (12, b"cora")], kind=3) is None)
r = ask(KNOWN, pxe(7)); check("a starting PC (UEFI) is answered", r, r)
if r:
    check("without ever giving an address", r["yiaddr"] == "0.0.0.0", r); print("     ", {k: v for k, v in r.items() if k != "o"}, sorted(r["o"]))
    check("the first answer only says: ask on port 4011 (naming the file here makes an Intel NUC7 start over for ever)", not r["file"] and 43 not in r["o"], r)
    d = ask(KNOWN, pxe(7), port=4011, kind=3, to=SERVER); f = (r["file"] or (d or {}).get("file")); check("and told what to load", bool(f), (r, d))
    a, size = tftp(f); check(f"loads {f}", a and a[:2] == b"MZ" and size == len(a), (size, a and len(a)))
    b, _ = tftp("snponly.efi"); h = urllib.request.urlopen(f"http://{SERVER}:8080/thinclient-boot/file/snponly.efi", timeout=8).read(); check("second part, the same over both ways", b and hashlib.sha256(b).digest() == hashlib.sha256(h).digest(), b and len(b))
    x, _ = tftp("autoexec.ipxe"); check("then openHAB's own start script", x and b"boot.ipxe" in x, x)
r = ask(KNOWN, pxe(0)); check("an old PC (BIOS) gets the BIOS version", r and "undionly" in (r["file"] or (ask(KNOWN, pxe(0), port=4011, kind=3, to=SERVER) or {}).get("file", "")), r)
i = ask(KNOWN, pxe(7) + [(77, b"iPXE")]); print("     iPXE asks again:", i and i["file"])
r = ask("02:00:00:00:99:02", pxe(7)); check("an unknown PC is answered too (it gets the 'not registered' screen)", r)
if ALONE: check("a PC to leave alone gets nothing", ask(ALONE, pxe(7)) is None and ask(ALONE, pxe(7), port=4011, kind=3, to=SERVER) is None)
# a Mac started with the N key: it has its address already, asks which images there are, then where the chosen one is
ME = [a for a in socket.gethostbyname_ex(socket.gethostname())[2]][0]; IMAC = (60, b"AAPLBSDPC/i386/iMac18,2"); LIST = b"\1\1\1\2\2\1\1\x0c\2\x20\0"
m = ask(KNOWN, [IMAC, (43, LIST)], kind=8, mine=ME); check("a Mac gets a list with one image", m and m["o"][60] == b"AAPLBSDPC" and m["o"][43][:3] == b"\1\1\1" and m["o"][43].endswith(b"openHAB") and not m["file"] and m["yiaddr"] == "0.0.0.0", m)
if m:
    pick = b"\1\1\2\2\2\1\1\3\4" + socket.inet_aton(SERVER) + b"\x08\4" + m["o"][43][9:13]
    f = ask(KNOWN, [IMAC, (43, pick)], kind=8, mine=ME); check("and then its start file", f and f["file"] in ("mac.efi", "mac-2.efi") and f["next"] == SERVER and f["o"][43][:3] == b"\1\1\2", f)
    a, size = tftp(f["file"]); check(f"loads {f['file']}", a and a[:2] == b"MZ" and size == len(a), size)
    check("asked twice within one start: the same file", ask(KNOWN, [IMAC, (43, pick)], kind=8, mine=ME)["file"] == f["file"])
    time.sleep(16); g = ask(KNOWN, [IMAC, (43, pick)], kind=8, mine=ME)["file"]; check("it never came back, so the next start gets the other file", g != f["file"], g)
    urllib.request.urlopen(f"http://{SERVER}:8080/thinclient-boot/boot.ipxe?mac={KNOWN.replace(':', '-')}&model=iMac18,2&serial=1&n=0", timeout=8).read()
    time.sleep(16); check("that one works: it stays", ask(KNOWN, [IMAC, (43, pick)], kind=8, mine=ME)["file"] == g)
check("the Startup Disk window, on a port of its own", ask(KNOWN, [IMAC, (43, LIST + b"\5\2\3\x21")], kind=8, mine=ME, back=801))
check("a Mac that only wants an address gets nothing", ask(KNOWN, [IMAC, (55, b"\1\3\6")]) is None and ask(KNOWN, [IMAC], kind=8, mine=ME) is None)
if ALONE: check("a Mac to leave alone gets nothing", ask(ALONE, [IMAC, (43, LIST)], kind=8, mine=ME) is None)
for n in ("../../etc/passwd", "/etc/passwd", "thinclient.xml", "..\\x"): a, e = tftp(n); check(f"no other files: {n}", a is None, a)
print("RESULT:", "all good" if not bad else f"{bad} wrong"); sys.exit(bool(bad))
