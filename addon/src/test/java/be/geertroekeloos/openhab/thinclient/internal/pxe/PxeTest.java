package be.geertroekeloos.openhab.thinclient.internal.pxe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

import org.junit.jupiter.api.Test;

class PxeTest {
    static final Inet4Address LOCAL = (Inet4Address) InetAddress.getLoopbackAddress();
    static final byte[] MAC = { 0x02, 0, 0, 0, 0, 0x21 };

    static byte[] question(int type, String vendor, int arch, boolean ipxe) {
        ByteBuffer b = ByteBuffer.allocate(600);
        b.put(new byte[] { 1, 1, 6, 0 }).putInt(0xCAFE).putShort((short) 0).putShort((short) 0x8000);
        b.position(28);
        b.put(MAC).position(236);
        b.putInt(DhcpPacket.COOKIE).put(new byte[] { 53, 1, (byte) type });
        if (vendor != null) {
            b.put((byte) 60).put((byte) vendor.length()).put(vendor.getBytes(StandardCharsets.US_ASCII));
        }
        if (arch >= 0) {
            b.put(new byte[] { 93, 2, 0, (byte) arch });
        }
        if (ipxe) {
            b.put(new byte[] { 77, 4 }).put("iPXE".getBytes(StandardCharsets.US_ASCII));
        }
        b.put((byte) 255);
        return Arrays.copyOf(b.array(), 400);
    }

    static DhcpPacket parse(byte[] q) {
        return DhcpPacket.parse(q, q.length);
    }

    static String file(byte[] answer) {
        return new String(answer, 108, 128, StandardCharsets.US_ASCII).split("\0", 2)[0];
    }

    static Set<Integer> options(byte[] answer) {
        Set<Integer> found = new HashSet<>();
        for (int i = 240; i < answer.length && answer[i] != (byte) 255; i += 2 + (answer[i + 1] & 0xff)) {
            found.add(answer[i] & 0xff);
        }
        return found;
    }

    ProxyDhcpServer server(Set<String> known) throws Exception {
        return new ProxyDhcpServer(LOCAL, "http://10.0.0.5:8080/thinclient-boot", known::contains,
                new ProxyDhcpServer.Ports(20067, 20068, 24011));
    }

    @Test
    void answersOnlyKnownNetworkBootQuestions() throws Exception {
        try (ProxyDhcpServer s = server(Set.of("02:00:00:00:00:21"))) {
            byte[] uefi = s.answerFor(parse(question(1, "PXEClient:Arch:00007", 7, false)), false);
            assertEquals("", file(uefi), "UEFI: the first answer names no file, the firmware then asks on 4011");
            assertFalse(options(uefi).contains(43), "nor anything about a boot menu");
            byte[] second = s.answerFor(parse(question(3, "PXEClient:Arch:00007", 7, false)), true);
            assertEquals("snponly-shim.efi", file(second));
            assertFalse(options(second).contains(43));
            assertArrayEquals(LOCAL.getAddress(), Arrays.copyOfRange(second, 20, 24), "where the file is");
            assertEquals(2, uefi[0]);
            assertEquals(0, ByteBuffer.wrap(uefi).getInt(16), "never hands out an address");
            assertEquals("undionly.kpxe", file(s.answerFor(parse(question(1, "PXEClient", 0, false)), false)));
            assertNull(s.answerFor(parse(question(1, "MSFT 5.0", -1, false)), false), "ordinary PC");
            assertNull(s.answerFor(parse(question(1, null, -1, false)), false), "ordinary device");
            assertNull(s.answerFor(parse(question(3, "PXEClient", 7, false)), false), "address request to the router");
            assertNull(s.answerFor(parse(question(1, "PXEClient", 11, false)), false), "ARM");
            assertEquals("http://10.0.0.5:8080/thinclient-boot/autoexec.ipxe",
                    file(s.answerFor(parse(question(1, "PXEClient", 7, true)), false)));
        }
        try (ProxyDhcpServer s = server(Set.of())) {
            assertNull(s.answerFor(parse(question(1, "PXEClient", 7, false)), false), "PC left to the old server");
        }
    }

    @Test
    void rubbishIsIgnored() {
        Random r = new Random(1);
        for (int i = 0; i < 20000; i++) {
            byte[] q = question(1, "PXEClient", 7, false);
            for (int k = 0; k < 6; k++) {
                q[240 + r.nextInt(60)] = (byte) r.nextInt();
            }
            DhcpPacket.parse(q, r.nextInt(q.length + 1));
        }
    }

    @Test
    void bootFilesAreInside() throws Exception {
        for (String n : List.of("snponly-shim.efi", "snponly.efi")) {
            byte[] d = BootFiles.read(n);
            assertNotNull(d, n);
            assertEquals('M', d[0]);
            assertEquals('Z', d[1]);
        }
        assertNotNull(BootFiles.read("undionly.kpxe"));
        assertNull(BootFiles.read("../OH-INF/addon/addon.xml"));
    }

    @Test
    void tftpSendsWholeFilesWithAndWithoutOptions() throws Exception {
        byte[] big = new byte[1_000_000];
        new Random(2).nextBytes(big);
        byte[] exact = Arrays.copyOf(big, 1024);
        Map<String, byte[]> files = Map.of("big", big, "exact", exact, "empty", new byte[0]);
        try (TftpServer s = new TftpServer(LOCAL, 0, (n, c) -> files.get(n))) {
            assertArrayEquals(big, fetch(s.port(), "big", 1468));
            assertArrayEquals(exact, fetch(s.port(), "/exact", 0));
            assertArrayEquals(new byte[0], fetch(s.port(), "empty", 0));
            assertNull(fetch(s.port(), "../../etc/passwd", 0));
        }
    }

    static byte[] fetch(int port, String name, int blksize) throws Exception {
        try (DatagramSocket c = new DatagramSocket(0, LOCAL)) {
            c.setSoTimeout(3000);
            String q = "\0\1" + name + "\0octet\0" + (blksize > 0 ? "tsize\0" + "0\0blksize\0" + blksize + "\0" : "");
            byte[] b = q.getBytes(StandardCharsets.US_ASCII);
            c.send(new DatagramPacket(b, b.length, LOCAL, port));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int block = blksize > 0 ? blksize : 512;
            while (true) {
                DatagramPacket p = new DatagramPacket(new byte[2000], 2000);
                c.receive(p);
                byte[] d = p.getData();
                if (d[1] == 5) {
                    return null;
                }
                byte[] ack = { 0, 4, d[1] == 6 ? 0 : d[2], d[1] == 6 ? 0 : d[3] };
                c.send(new DatagramPacket(ack, 4, p.getSocketAddress()));
                if (d[1] == 3) {
                    out.write(d, 4, p.getLength() - 4);
                    if (p.getLength() - 4 < block) {
                        return out.toByteArray();
                    }
                }
            }
        }
    }
}
