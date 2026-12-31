package be.geertroekeloos.openhab.thinclient.internal.pxe;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The part of a DHCP packet that network booting needs (RFC 2131 / 4578). Parsing never throws on rubbish from the
 * network: {@link #parse} answers null.
 */
public final class DhcpPacket {
    static final int COOKIE = 0x63825363;
    static final int OPT_TYPE = 53, OPT_SERVER_ID = 54, OPT_VENDOR_CLASS = 60, OPT_VENDOR = 43, OPT_BOOTFILE = 67,
            OPT_USER_CLASS = 77, OPT_ARCH = 93, OPT_GUID = 97;
    static final byte BSDP_TYPE = 1, BSDP_LIST = 1, BSDP_SELECT = 2;
    /** Kind of image and our number for it, as Apple writes it; Macs accept this one with every way of starting. */
    private static final byte[] MAC_IMAGE = { (byte) 0x81, 0, 5, 0x2a };
    static final int DISCOVER = 1, OFFER = 2, REQUEST = 3, ACK = 5, INFORM = 8;

    final int xid;
    final int flags;
    final byte[] ciaddr;
    final byte[] mac;
    final Map<Integer, byte[]> options;

    private DhcpPacket(int xid, int flags, byte[] ciaddr, byte[] mac, Map<Integer, byte[]> options) {
        this.xid = xid;
        this.flags = flags;
        this.ciaddr = ciaddr;
        this.mac = mac;
        this.options = options;
    }

    static DhcpPacket parse(byte[] data, int length) {
        if (length < 241 || data[0] != 1 || data[1] != 1 || data[2] != 6) {
            return null;
        }
        ByteBuffer b = ByteBuffer.wrap(data, 0, length);
        if (b.getInt(236) != COOKIE) {
            return null;
        }
        Map<Integer, byte[]> options = new LinkedHashMap<>();
        int i = 240;
        while (i < length) {
            int code = data[i] & 0xff;
            if (code == 255) {
                break;
            }
            if (code == 0) {
                i++;
                continue;
            }
            if (i + 1 >= length) {
                return null;
            }
            int len = data[i + 1] & 0xff;
            if (i + 2 + len > length) {
                return null;
            }
            options.putIfAbsent(code, Arrays.copyOfRange(data, i + 2, i + 2 + len));
            i += 2 + len;
        }
        return new DhcpPacket(b.getInt(4), b.getShort(10) & 0xffff, Arrays.copyOfRange(data, 12, 16),
                Arrays.copyOfRange(data, 28, 34), options);
    }

    int type() {
        byte[] v = options.get(OPT_TYPE);
        return v == null || v.length != 1 ? 0 : v[0];
    }

    String vendorClass() {
        byte[] v = options.get(OPT_VENDOR_CLASS);
        return v == null ? "" : new String(v, StandardCharsets.US_ASCII);
    }

    /** A Mac that looks for a network start (Apple's BSDP): "AAPLBSDPC/i386/iMac18,2". */
    boolean isMac() {
        return vendorClass().startsWith("AAPLBSDPC/i386");
    }

    /** One of Apple's own fields inside option 43; null when it is not there or the packet is damaged. */
    byte[] apple(int code) {
        byte[] v = options.get(OPT_VENDOR);
        for (int i = 0; v != null && i + 1 < v.length; i += 2 + (v[i + 1] & 0xff)) {
            int end = i + 2 + (v[i + 1] & 0xff);
            if ((v[i] & 0xff) == code) {
                return end > v.length ? null : Arrays.copyOfRange(v, i + 2, end);
            }
        }
        return null;
    }

    boolean isIpxe() {
        byte[] v = options.get(OPT_USER_CLASS);
        return v != null && new String(v, StandardCharsets.US_ASCII).contains("iPXE");
    }

    /** Processor architecture (RFC 4578): 0 = BIOS, 7 and 9 = UEFI x64, 16 = UEFI HTTP boot x64; -1 = not given. */
    int arch() {
        byte[] v = options.get(OPT_ARCH);
        return v == null || v.length < 2 ? -1 : ((v[0] & 0xff) << 8) | (v[1] & 0xff);
    }

    boolean isUefi() {
        return arch() == 7 || arch() == 9;
    }

    public String macAddress() {
        return HexFormat.ofDelimiter(":").formatHex(mac);
    }

    /** A proxy-DHCP answer: it never carries an address or lease (the router gives those), only where to boot from. */
    byte[] bootAnswer(int type, byte[] server, String bootFile, String answerClass) {
        ByteBuffer b = ByteBuffer.allocate(1024);
        b.put((byte) 2).put((byte) 1).put((byte) 6).put((byte) 0).putInt(xid).putShort((short) 0)
                .putShort((short) flags);
        b.put(ciaddr).put(new byte[4]).put(server).put(new byte[4]);
        b.put(mac).put(new byte[10]).put(new byte[64]);
        byte[] file = bootFile.getBytes(StandardCharsets.US_ASCII);
        boolean inHeader = file.length < 128;
        b.put(inHeader ? Arrays.copyOf(file, 128) : new byte[128]);
        b.putInt(COOKIE);
        option(b, OPT_TYPE, new byte[] { (byte) type });
        option(b, OPT_SERVER_ID, server);
        option(b, OPT_VENDOR_CLASS, answerClass.getBytes(StandardCharsets.US_ASCII));
        byte[] guid = options.get(OPT_GUID);
        if (guid != null) {
            option(b, OPT_GUID, guid);
        }
        if ("PXEClient".equals(answerClass) && !isIpxe() && !isUefi()) {
            // PXE discovery control = 8: no server search, just load the file named here. Old PCs (BIOS) only: UEFI
            // gets the file name on port 4011 and nothing about a menu.
            option(b, OPT_VENDOR, new byte[] { 6, 1, 8, (byte) 255 });
        }
        if (!inHeader || !"PXEClient".equals(answerClass) || isIpxe()) {
            option(b, OPT_BOOTFILE, file);
        }
        b.put((byte) 255);
        return Arrays.copyOf(b.array(), Math.max(b.position(), 300));
    }

    /**
     * An answer in Apple's BSDP: the list with our one image, or where the chosen image is. Like the others it carries no
     * address.
     */
    byte[] macAnswer(byte[] server, String bootFile) {
        ByteBuffer v = ByteBuffer.allocate(64);
        byte[] name = "openHAB".getBytes(StandardCharsets.US_ASCII);
        byte[] kind = apple(BSDP_TYPE);
        if (bootFile == null) {
            v.put(new byte[] { BSDP_TYPE, 1, BSDP_LIST, 4, 2, (byte) 0x80, 0, 7, 4 }).put(MAC_IMAGE);
            v.put((byte) 9).put((byte) (5 + name.length)).put(MAC_IMAGE).put((byte) name.length).put(name);
        } else {
            byte[] chosen = apple(8);
            v.put(new byte[] { BSDP_TYPE, 1, kind == null ? BSDP_SELECT : kind[0], 8, 4 })
                    .put(chosen != null && chosen.length == 4 ? chosen : MAC_IMAGE);
        }
        ByteBuffer b = ByteBuffer.allocate(1024);
        b.put((byte) 2).put((byte) 1).put((byte) 6).put((byte) 0).putInt(xid).putShort((short) 0)
                .putShort((short) flags);
        b.put(ciaddr).put(new byte[4]).put(server).put(new byte[4]);
        b.put(mac).put(new byte[10]).put(new byte[64]);
        b.put(Arrays.copyOf((bootFile == null ? "" : bootFile).getBytes(StandardCharsets.US_ASCII), 128));
        b.putInt(COOKIE);
        option(b, OPT_TYPE, new byte[] { ACK });
        option(b, OPT_SERVER_ID, server);
        option(b, OPT_VENDOR_CLASS, "AAPLBSDPC".getBytes(StandardCharsets.US_ASCII));
        option(b, OPT_VENDOR, Arrays.copyOf(v.array(), v.position()));
        b.put((byte) 255);
        return Arrays.copyOf(b.array(), Math.max(b.position(), 300));
    }

    private static void option(ByteBuffer b, int code, byte[] value) {
        b.put((byte) code).put((byte) value.length).put(value);
    }
}
