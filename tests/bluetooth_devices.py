#!/usr/bin/env python3
"""A mouse, a keyboard, a headset or a stranger that is not there: ./bluetooth_devices.py <what> <number of the virtual radio> <file with orders>
Google's Bumble is the device, btvirt the radio (see bluetooth_test.sh). It prints what happens; orders are lines appended to the file."""
import asyncio, logging, os, sys
logging.basicConfig(level=os.environ.get("BUMBLE", "WARNING"))
from bumble import avdtp, a2dp, hci, hfp, rfcomm, data_types
from bumble.core import AdvertisingData, PhysicalTransport
from bumble.device import Device, DeviceConfiguration
from bumble.gatt import *
from bumble.pairing import PairingConfig, PairingDelegate
from bumble.transport import open_transport
WHAT, RADIO, ORDERS = sys.argv[1:4]
say = lambda *a: print(*a, flush=True)
POINTER = bytes.fromhex("05010902a1010901a1008501050919012903150025019503750181029501750581030501093009311581257f750895028106c0c0")
KEYS = bytes.fromhex("05010906a1018501050719e029e71500250175019508810295017508810195067508150025650507190029658100c0")

class Typist(PairingDelegate):
    """Types the code that openHAB's page shows."""
    async def get_number(self):
        say("code?")
        while not (text := [l for l in open(ORDERS).read().split("\n") if l.startswith("code ")]): await asyncio.sleep(0.2)
        return int(text[-1].split()[1])

async def main():
    async with await open_transport("hci-socket:" + RADIO) as t:
        low = WHAT in ("mouse", "keyboard")
        c = DeviceConfiguration(name={"mouse": "MX Test 3S", "keyboard": "Keys Test", "headset": "Zone Test", "stranger": "Stranger"}[WHAT], class_of_device=0x5A020C if WHAT == "stranger" else 0x240404,
                                le_enabled=low, classic_enabled=not low, address=hci.Address(f"F0:F1:F2:F3:F4:0{RADIO}"), irk=bytes(15) + bytes([int(RADIO)]))
        d = Device.from_config_with_hci(c, t.source, t.sink)
        d.pairing_config_factory = lambda _: PairingConfig(sc=True, mitm=WHAT == "keyboard", bonding=True, delegate=Typist(PairingDelegate.KEYBOARD_INPUT_ONLY) if WHAT == "keyboard" else PairingDelegate())
        report, links, got = None, [], {"music": 0, "speech": 0, "sco": None}

        def connected(link):
            links[:] = [link]; say("connected")
            link.on("disconnection", lambda r: (links.clear(), say("disconnected")))
            link.on("pairing", lambda k: say("paired")); link.on("pairing_failure", lambda r: say("pairing failed", r))
            link.on("sco_request", lambda kind: asyncio.ensure_future(answer(link)))
            link.on("sco_connection", speech)
        d.on("connection", connected)
        heard_of = d.host.on_hci_synchronous_connection_complete_event
        def right(e):  # btvirt names the wrong side here
            if links: e.bd_addr = links[0].peer_address
            heard_of(e)
        d.host.on_hci_synchronous_connection_complete_event = right
        async def answer(link):
            say("call")
            await d.send_async_command(hci.HCI_Accept_Synchronous_Connection_Request_Command(bd_addr=link.peer_address, transmit_bandwidth=8000, receive_bandwidth=8000, max_latency=0xFFFF, voice_setting=0x0060, retransmission_effort=0xFF, packet_type=0x03FF))
        def speech(s):
            got["sco"] = s; say("microphone on"); s.on("disconnection", lambda r: (got.update(sco=None), say("microphone off")))
            def heard(p): got["speech"] += 1
            async def speak():  # like a real one: from the first moment, about 8000 samples a second
                while got["sco"] is s: d.host.send_sco_sdu(connection_handle=s.handle, sdu=bytes(48)); await asyncio.sleep(0.003)
            asyncio.ensure_future(speak())
            s.sink = heard
        if low:
            size = 3 if WHAT == "mouse" else 8
            report = Characteristic(GATT_REPORT_CHARACTERISTIC, Characteristic.Properties.READ | Characteristic.Properties.NOTIFY, Characteristic.READ_REQUIRES_ENCRYPTION, bytes(size), [Descriptor(GATT_REPORT_REFERENCE_DESCRIPTOR, Descriptor.READABLE, bytes([1, 1]))])
            one = lambda u, v: Characteristic(u, Characteristic.Properties.READ, Characteristic.READABLE, v)
            d.add_services([Service(GATT_HUMAN_INTERFACE_DEVICE_SERVICE, [one(GATT_PROTOCOL_MODE_CHARACTERISTIC, b"\1"), one(GATT_HID_INFORMATION_CHARACTERISTIC, bytes([0x11, 1, 0, 3])),
                                Characteristic(GATT_HID_CONTROL_POINT_CHARACTERISTIC, Characteristic.WRITE_WITHOUT_RESPONSE, Characteristic.WRITEABLE, CharacteristicValue(write=lambda *a: None)),
                                one(GATT_REPORT_MAP_CHARACTERISTIC, POINTER if WHAT == "mouse" else KEYS), report]),
                            Service(GATT_BATTERY_SERVICE, [one(GATT_BATTERY_LEVEL_CHARACTERISTIC, bytes([80]))])])
            sub = data_types.Appearance.HumanInterfaceDeviceSubcategory
            d.advertising_data = bytes(AdvertisingData([data_types.CompleteLocalName(c.name), data_types.Flags(AdvertisingData.Flags.LE_LIMITED_DISCOVERABLE_MODE | AdvertisingData.Flags.BR_EDR_NOT_SUPPORTED),
                data_types.IncompleteListOf16BitServiceUUIDs([GATT_HUMAN_INTERFACE_DEVICE_SERVICE]), data_types.Appearance(data_types.Appearance.Category.HUMAN_INTERFACE_DEVICE, sub.MOUSE if WHAT == "mouse" else sub.KEYBOARD)]))
            await d.power_on(); await d.start_advertising(auto_restart=True)
        else:
            if WHAT == "headset":
                f = hfp.HfConfiguration(supported_hf_features=[hfp.HfFeature.REMOTE_VOLUME_CONTROL, hfp.HfFeature.HF_INDICATORS], supported_hf_indicators=[hfp.HfIndicator.BATTERY_LEVEL], supported_audio_codecs=[hfp.AudioCodec.CVSD])
                def talk(dlc):
                    say("telephone profile"); asyncio.ensure_future(hfp.HfProtocol(dlc, f).run())
                channel = rfcomm.Server(d).listen(talk)
                d.sdp_service_records = {0x10001: a2dp.make_audio_sink_service_sdp_records(0x10001), 0x10002: hfp.make_hf_sdp_records(0x10002, channel, f)}
                S = a2dp.SbcMediaCodecInformation
                every = lambda e: e(sum(x.value for x in e))
                def music(server):
                    say("music profile")
                    def played(p): got["music"] += 1
                    server.add_sink(avdtp.MediaCodecCapabilities(media_type=avdtp.AVDTP_AUDIO_MEDIA_TYPE, media_codec_type=a2dp.A2DP_SBC_CODEC_TYPE, media_codec_information=S(sampling_frequency=every(S.SamplingFrequency), channel_mode=every(S.ChannelMode),
                        block_length=every(S.BlockLength), subbands=every(S.Subbands), allocation_method=every(S.AllocationMethod), minimum_bitpool_value=2, maximum_bitpool_value=53))).on("rtp_packet", played)
                avdtp.Listener.for_device(d).on("connection", music)
            await d.power_on(); await d.set_discoverable(True); await d.set_connectable(True)
        say("ready", d.random_address if low else d.public_address)
        done = 0
        while True:
            lines = open(ORDERS).read().split("\n")[:-1] if os.path.exists(ORDERS) else []
            for l in lines[done:]:
                verb, *more = l.split()
                try:
                    if verb == "move" and links: await d.notify_subscribers(report, bytes([0, 5, 3]) if WHAT == "mouse" else bytes([0, 0, 4, 0, 0, 0, 0, 0])); await d.notify_subscribers(report, bytes(len(report.value))); say("moved")
                    elif verb == "away" and links: await links[0].disconnect()
                    elif verb == "count": say("music", got["music"], "speech", got["speech"])
                    elif verb == "intrude":
                        link = await d.connect(more[0], transport=PhysicalTransport.BR_EDR, timeout=10); await asyncio.wait_for(link.authenticate(), 15); say("intruder is in")
                except Exception as e: say(verb, "failed:", type(e).__name__, e)
            done = len(lines); await asyncio.sleep(0.2)
asyncio.run(main())
