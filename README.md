# Thin clients from openHAB

Small PCs (NUC, Dell) and older iMacs start from the network, run a small Linux completely in memory and show a Windows PC over RDP.
openHAB is the boot server and the place where they are managed: no second server, no extra service.

This is an independent add-on, not made or supported by the openHAB project. It runs with three PCs since December 2026; expect rough edges.
openHAB and its logo belong to the openHAB Foundation, Windows to Microsoft.

```
PC starts ──DHCP──> router: address only
          ──PXE───> openHAB add-on: "start from me" (ProxyDHCP 67 / 4011, TFTP 69)
          ──HTTP──> openHAB add-on: iPXE script, Linux, image (≈ 0.65 GB, once per start)
          ──RDP───> its Windows PC                       (no longer needs openHAB for this)
          ──HTTP──> openHAB: its settings, then its state every 15 s
openHAB   ──SSH───> PC: commands, terminal, messages, restart
```

If openHAB is down, a PC that is already on keeps working; only starting a PC needs openHAB.

| folder | what |
|---|---|
| `addon/` | the openHAB add-on (one jar): boot server, web page, REST, SSH, automations |
| `image/` | the Linux of the thin clients: `build.sh` makes it in a throwaway container, `freerdp.sh` makes a newer FreeRDP than Debian's |
| `install/` | `pack.sh` collects everything for the openHAB machine, `install.sh` puts it there (and removes it) |
| `tests/` | `api_test.py` (whole life of a client through a running openHAB), `web_test.py` (the page), `pc_test.py` (daily life of a PC), `places_test.py` (three screens on a PC), `screens_test.py` (the sums behind that), `bluetooth_test.sh` (mouse, keyboard and headset over an imitated radio, on a test machine), `pxe_test.py` (starting PCs and Macs), `network_test.sh` (the office card), `install_test.sh`, `boot_test.sh` + `windows_sees.ps1` (a complete start in a virtual PC on a test machine, and what Windows then gets), `grow_test.sh` |

## Using it

Page: `http://<openHAB>:8080/thinclient`. It stands on its own: no page around it in openHAB's menu. Administrators of openHAB only, in the
language of openHAB (NL / FR / EN).

- **Add a PC**: set it to start from the network (UEFI, IPv4) and switch it on. It shows its MAC address, waits a minute
  and appears on the page; press *Toevoegen*. Or type the MAC address yourself with *Pc toevoegen*.
- **A PC that still starts from another server** stays on the *leave alone* list; the page says so, and *Van hier laten starten*
  takes it off. Remove it from the other server first.
- **Many PCs at once**: copy `install/start.example.json` to `install/start.json` and fill in your own before `pack.sh`. It is read once,
  when an administrator opens the page and nothing is set up yet. Without it you start with an empty page.
- **Changing over from openthinclient**, all at once: everybody out of Windows, switch the old server off, then
  restart the PCs. Not while somebody works: its PCs read files from it (NFS) as long as they are on. Back again: switch *openHAB's*
  boot server off (disable the thing) and the old one on.
- **Delete a PC**: Settings → *Verwijderen*. It then starts from its own disk again.
- **Per PC**: Windows PC and user, log in automatically or ask for the password, screens, keyboard, language, sound,
  microphone, camera, USB sticks, card reader (eID), clipboard, what happens when nobody is there.
- **Another Windows PC**: tab *Windows-pc's* has the list to choose from. On the login screen of a PC its own Windows PC is
  filled in; whoever sits there may pick another one, for that session only. Per PC it can be switched off.
- **Nobody there**: after 5 minutes without keyboard or mouse all screens go off, and whoever comes back logs in again
  (everything is still open in Windows); after 30 minutes the PC sleeps, and a key, the mouse or *Aanzetten* wakes it. A PC
  that logs in by itself connects again without a question. Per PC: both times, and whether a new login is needed. A
  recording microphone (a call) or a busy USB stick counts as somebody being there.
- **Several screens**: tab *Schermen* of a PC shows them as boxes; drag each one to where it really stands (or use the arrow keys). Per screen: use it
  or not, main screen (taskbar and login), resolution, size of text and buttons, rotation. *Toon nummers* puts the number on every screen.
  *Opslaan en toepassen* connects again at once; everything stays open in Windows. *Automatisch* puts them next to each other again.
- **Does it wake up?** *Status* → *Slapen en wekken testen*: the PC sleeps, openHAB sends its wake signal after 45 seconds, and if that does not
  work the PC's own clock wakes it after 2.5 minutes. *Onderdelen* then says which of the two it was, and shows the BIOS, the network card,
  sound, camera and card reader that Linux found.
- **Bluetooth**: tab *Bluetooth* of a PC that is on. Put the mouse, keyboard or headset in pairing mode, press *Zoeken*, then *Koppelen*; for a keyboard
  the page shows the code to type on it. openHAB keeps the pairing, so it is back after every start. A paired mouse or keyboard also wakes a
  sleeping PC, if its Bluetooth stays powered. Windows gets the headset as ordinary sound; during a call it switches to the headset's speech mode by itself. The
  headset's own answer / hang-up button does not reach programs in Windows.
- **With its own USB receiver** (Logitech Bolt, Unifying, headset dongles): plug it in, nothing to pair. The same for a PC without Bluetooth; a USB
  Bluetooth adapter works too. *Status* → *Onderdelen* tells whether Linux found Bluetooth.
- **Screen**: button *Scherm* shows what is on the PC's screens, in the browser (noVNC). First only watching; *Muis en
  toetsenbord overnemen* takes over. Whoever sits at the PC sees a strip at the top as long as somebody watches. What is
  copied in Windows does not come along. It runs over openHAB's SSH connection: the PC has no open port for it.
- **SSH**: a terminal in the page, and a box for one command. openHAB logs in with its own key; the PCs have no password.

### An iMac

Macs with an Intel processor from before the T2 chip can start from the network (Apple's NetBoot). The add-on answers them too:

- Once: switch it on and hold **N**. macOS stays on the disk and comes back at the next ordinary start. If it stays at a black screen or a globe, hold
  the power button and try again: the add-on then gives its second start file by itself, and remembers which one worked.
- Always: start with Cmd+R, open the Terminal and type `csrutil netboot add <address of openHAB in the office network>`; back in macOS
  `sudo bless --netboot --server bsdp://<that address>`. Back to macOS: hold Option at the start and choose the disk.

Bluetooth: macOS and this Linux use the same radio address, so pairing a device in one of them breaks its pairing in the other. A mouse with several
channels (Easy-Switch) gets another channel for each; a headset has to be paired again after changing over.

Macs with a T2 or Apple chip cannot do this. Tried with an imitated iMac18,2 (`pxe_test.py`), not on many real ones.

### Automations

Every PC is a thing `thinclient:client:server:<mac>` with channels `power`, `state`, `connected`, `command`, `message`,
`load`, `memory`, `temperature`, `started`, and a trigger `event` (`STARTING STARTED CONNECTED DISCONNECTED LOGIN_FAILED
ASLEEP AWAKE OFF`). The server has `online-count`, `connected-count` and the trigger `NEW_PC`. *Maak ook items* makes the items at once.

Rule actions (UI rules, or in a script):

```java
val pc = getActions("thinclient", "thinclient:client:server:020000000021")
pc.wake()  pc.shutdown()  pc.reboot()  pc.reconnect()
pc.showMessage("Om 17 uur wordt Windows herstart")
val out = pc.runCommand("uptime")
```

A PC that is off or asleep keeps its Thing ONLINE, so rules that report Things that are OFFLINE leave the PCs alone; OFFLINE means a real
fault. Use the items *Power* and *State* to know whether a PC is on.

## The Linux of the PCs

Debian 13 with the newest kernel that Debian has signed (December 2026: 7.4; Secure Boot needs the signature), firmware and graphics
drivers from Debian's backports, and FreeRDP 3.35.0, which `image/freerdp.sh` builds with Debian's own recipe. As soon as Debian has
a newer FreeRDP, a new image takes that one by itself. The PC's own windows (login, messages) are `usr/lib/thinclient/window` with
`usr/share/thinclient/look.css`, in openHAB's colours; the openHAB logo stands on the screen during the start. Intel, AMD and NVIDIA graphics, wired network
cards of all common brands, sound of laptops and small PCs. No desktop: a login window, then Windows full screen. Rebuild
the image now and then for security updates; a PC takes the new one at its next start.

## Building and installing

```bash
docker run --rm -v "$PWD/addon":/a -w /a maven:3.9-eclipse-temurin-21 mvn -B -Dout.dir=/a/out package   # the add-on
image/freerdp.sh                                                                                          # FreeRDP 3.35.0 (out/debs)
image/build.sh out/image                                                                                 # the Linux
install/pack.sh addon/out/*.jar out/image out/install
```

On the openHAB machine: `sudo bash install.sh 192.168.50.5/24 <MAC of the office card>`. It checks the files, puts the image
in `/var/lib/openhab-thinclient` (not in openHAB's data folder, which goes into every back-up), sets up the office card (its address is used only for traffic from that address, so
openHAB's own network does not change), allows openHAB the ports below 1024 and nothing else, and restarts openHAB.
`sudo bash install.sh --remove` takes it all away.
A newer version: `sudo bash update.sh` from the new package (openHAB restarts, PCs that are on work on and get a new Linux at their next start).
A bigger disk for the openHAB machine: `sudo bash update.sh off` (or `sudo poweroff`), enlarge the disk in the hypervisor while the machine is off, start it,
then `sudo bash grow.sh`: Linux takes the new space while openHAB runs (tried on trial disks by `tests/grow_test.sh`).

## Limits

- The office network needs a network card on the openHAB VM: PXE answers do not pass a router.
- A PC needs 4 GB of memory: the image stays in it.
- UEFI Secure Boot works (signed iPXE and Debian's signed kernel); Wi-Fi does not, a PC needs a cable.
- The settings of a PC, with the saved password if it logs in automatically, go over plain HTTP inside the office
  network. A PC needs the start token it got while booting to read them. Whoever can plug into the office network and
  copy a PC's MAC address can get that token, so automatic login is for PCs where that is acceptable. The same goes for its
  Bluetooth pairings.
- A saved Windows password is readable for openHAB's administrators and in openHAB's own database and its back-ups, like
  the password of any other add-on. Without automatic login none needs to be saved.

## Licence

[Eclipse Public License 2.0](LICENSE), the same as openHAB. Parts by others keep their own licence, see
[NOTICE.txt](addon/src/main/resources/NOTICE.txt) (xterm.js, noVNC, iPXE) and
[inter-LICENSE.txt](addon/src/main/resources/web/inter-LICENSE.txt) (the font Inter). The Linux image is made of Debian packages, each
under its own licence.
