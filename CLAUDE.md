# Thin clients (openHAB add-on + Linux image)

What it is and how to use, build and install it: `README.md`. Rules that must not break:

- **Everything runs inside openHAB**. No dnsmasq,
  no second service or container on the openHAB machine.
- **The add-on answers only known PCs, and unknown ones only with the "not registered" screen**; a MAC in *leaveAlone* gets
  no answer at all, also when it is a known PC: during a change of server two servers must never both answer. ProxyDHCP never hands out addresses: the UDM does.
- **Never replace the add-on while openHAB runs**: Pax Web keeps the old servlets ("existing mappings"), and after one or a few
  times `/thinclient` or `/thinclient-boot` is gone until openHAB restarts. `install/update.sh` stops it first.
- **The Linux image stays out of openHAB's data folder** (`/var/lib/openhab-thinclient/image`, `install/image.sh`): its back-ups
  would take 600 MB along every time.
- **No page in openHAB's own menu**: the page stands on its own. The first version made one, and the add-on only cleans that up.
- **A PC that is off or asleep keeps its Thing ONLINE** (rules in openHAB often report Things that are OFFLINE). OFFLINE is
  only for real faults: wrong or double MAC, a PC that cannot start, the boot server itself. On or off is in the items Power and State.
- **Watching a screen**: only over openHAB's SSH (`nn-thin view`), never an open port on the PC, and whoever sits there always
  sees a strip that says so (`watchers()` in the session script), also above full-screen Windows.
- **UEFI PCs get the start file's name only on port 4011**, never in the first answer (no option 43 there either). An Intel
  NUC7 (firmware 2022) otherwise starts over for ever without loading anything; seen on a real one, while the
  virtual PC (OVMF) took it both ways. So a good start of the virtual PC does not prove a real one.
- **A Mac asks in Apple's way** (BSDP, `DhcpPacket.macAnswer`): it already has its address and sends DHCPINFORM, so the answer goes to that address and
  to the port it names. Two start files, because some Macs hang with one of them: `ThinClientService.macFile` gives the other one when
  the last start never came back for `boot.ipxe`. The start script for a Mac has no `shim` line, a Mac has no Secure Boot of Microsoft's kind.
- **Where screens stand is worked out in `usr/lib/thinclient/screens`**, without touching a screen, so `tests/screens_test.py` can try thousands of
  arrangements. The page does the same sum in `web/screens.js`: change both. Nothing saved may leave a PC without a picture: an unknown
  screen, a refused resolution or a card that cannot scale falls back to something that works.
- **A new arrangement never disturbs who is working**: at once on the login screen, otherwise at the next connection.
- **Our page, `/rest/thinclient` and the log never show a password** (`passwordSaved` only). A PC gets it from
  `/thinclient-boot/settings`, with its start token and only when *autoLogin* is on. openHAB itself keeps it readable, as for
  every add-on: in its database and for administrators in the Thing's own page (checked: not for others, also
  not over `/rest/events`).
- **A refused password is never tried again by itself** (`image/files/usr/lib/thinclient/session`): it would lock the
  Windows account.
- **Bluetooth pairings are secrets** (they hold the link keys): `keys/bluetooth-<mac>.json`, only for the PC itself with its start token, never on the
  page, in REST or in the log; deleted with the PC. The page only sees names, addresses and the state (`report.bluetooth`).
- **`bluetooth.service` is disabled on purpose**: `usr/lib/thinclient/bluetooth` puts the pairings back first and then starts it. Without an answer of
  openHAB it never sends an empty list back. BlueZ has no setting to be closed for pairing, so that program sets `Pairable` to false itself.
- **A Bluetooth microphone is no sound card for the kernel**: `on_headset()` in the session asks for an open speech link instead. Take it away and
  the screens go off in the middle of a call.
- **`bluetooth_test.sh` runs in the image mounted on a test machine** (never on the openHAB machine or a server in use: it loads drivers). It needs the repaired
  `btvirt` that `tools` makes: Debian's own loses packets with two devices at once, and gives both ends another number.
- **SSH only to the PC that reported**: the host key is new at every start and comes with the PC's own report.
- Texts exist in NL / FR / EN in three places: `OH-INF/i18n`, `web/words.js`, `WORDS` in the session script.
- openHAB wants ALL required settings in one `updateConfiguration`; go through `ThinClientResource.configure`.
- Test in a throwaway `openhab/openhab:<version>` container (`tests/api_test.py` deletes the thin client server at the
  start and at the end: never point it at the real openHAB).
- openHAB major versions change Jetty / servlet packages: rebuild against the new BOM before upgrading openHAB.
- **The kernel is always one that Debian signed** (`image/inside.sh`, the `newer` pin: the newest of backports, unstable and
  experimental); a home-made one does not start with Secure Boot on. Only the kernel may come from there, never another package.
- **FreeRDP is ours while it is newer than Debian's** (`image/freerdp.sh`, version `x~nn1`, lower than Debian's of the same
  number). Look for a new release now and then: as long as it is ours, Debian sends no security updates for it.
- **`-grab-mouse` stays in the session's FreeRDP options**: otherwise FreeRDP keeps the mouse after a click in Windows and the
  first click on a message lands in Windows. `ontop` ties messages to the full-screen window, or they lie under it.
- **"Nobody there" is the session's own work** (class `Rest`), not X's or systemd's: one idle time for screens, login and sleep.
  Every loop that waits must call `rest()`, otherwise a PC stays on in that state. The agent sends `asleep` and then keeps
  quiet until the PC has really slept (`systemctl suspend` returns before that).
- **A request from openHAB is noted as seen before it is carried out** (`request`): one that went wrong came back at every new
  start of the screen, and the PC was stuck.
- **The clock of a PC comes from openHAB** (`now` in its answers): the PCs have no time server.
- **Our windows have no main button when nothing can be done** (`window`): Enter must never restart or switch off a PC.
- **Firmware and Mesa come from trixie-backports, FreeRDP at least from there.** Never go back to
  FreeRDP 3.15 of Debian 13: its security patch makes the camera send nothing, while Windows still lists it as fine. After a
  FreeRDP update, take a picture through the camera (`modprobe vivid` on the PC gives a test camera) and compare the
  `XF_EXIT_*` codes with the session script.
- **Graphics drivers stay out of the initrd** (`setup`): there they would load without firmware and stay dead.
- **`boot_test.sh` uses software emulation, never KVM**: a 7.3 kernel under nested KVM crashed the whole test machine. It
  is slow: leave half a second between keys. FreeRDP's own server, the stand-in for Windows, keeps the microphone open: switch
  *microphone* off in the PC's settings there, or the screens never go off.
- **In that virtual PC a turned or enlarged screen stays as it was** (31/12/2026: the login window was there, the picture did not show it). A known fault
  of Xorg's modesetting driver with graphics cards that must be told about every change (xserver merge request 684); ordinary screens are fine there.
  Judge those by `xwininfo`, or on a real PC. Real Intel and AMD cards show their memory directly.
- No screenshots and no recordings of screens: left out on purpose. Watching is live only, and visible for whoever sits there.
- **No real names, addresses or MAC addresses in this repository**: your own PCs go in `install/start.json`, which git ignores.
