package be.geertroekeloos.openhab.thinclient.internal.pxe;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.Arrays;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tells starting PCs where to boot from, next to the router that hands out the addresses ("proxy DHCP"). It never gives
 * out an address itself, so it cannot disturb the network's own DHCP server.
 */
public class ProxyDhcpServer implements AutoCloseable {

    /** Decides per PC; called for every network-boot question. */
    public interface Policy {
        boolean answer(String mac);

        /** The start file for this Mac; called once for every start. */
        default String macFile(String mac) {
            return BootFiles.MAC.get(0);
        }
    }

    public record Ports(int dhcp, int client, int pxe) {
        public static final Ports STANDARD = new Ports(67, 68, 4011);
    }

    private static final InetAddress BROADCAST = address(255, 255, 255, 255);

    private final Logger logger = LoggerFactory.getLogger(ProxyDhcpServer.class);
    private final Inet4Address server;
    private final String httpBase;
    private final Policy policy;
    private final Ports ports;
    private final DatagramSocket listen;
    private final DatagramSocket send;
    private final DatagramSocket pxe;
    private volatile boolean closed;

    public ProxyDhcpServer(Inet4Address server, String httpBase, Policy policy, Ports ports) throws SocketException {
        this.server = server;
        this.httpBase = httpBase;
        this.policy = policy;
        this.ports = ports;
        DatagramSocket l = null, s = null, p = null;
        try {
            // "any" to receive the broadcasts; a second socket on the office address so the answers leave through that
            // network card (Linux picks the card from the source address for 255.255.255.255)
            l = open(new InetSocketAddress(ports.dhcp()));
            s = open(new InetSocketAddress(server, ports.dhcp()));
            p = open(new InetSocketAddress(server, ports.pxe()));
        } catch (SocketException e) {
            close(l, s, p);
            throw e;
        }
        listen = l;
        send = s;
        pxe = p;
        start("dhcp", listen, false);
        start("dhcp-unicast", send, false);
        start("pxe", pxe, true);
    }

    private static DatagramSocket open(InetSocketAddress address) throws SocketException {
        DatagramSocket socket = new DatagramSocket(null);
        try {
            socket.setReuseAddress(true); // the openHAB network binding may listen on the same port
            socket.setBroadcast(true);
            socket.bind(address);
            return socket;
        } catch (SocketException e) {
            socket.close();
            throw e;
        }
    }

    private void start(String name, DatagramSocket socket, boolean direct) {
        Thread t = new Thread(() -> loop(socket, direct), "OH-binding-thinclient-" + name);
        t.setDaemon(true);
        t.start();
    }

    private void loop(DatagramSocket socket, boolean direct) {
        byte[] buffer = new byte[2048];
        while (!closed) {
            DatagramPacket in = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(in);
                handle(in, direct);
            } catch (IOException | RuntimeException e) {
                if (!closed) {
                    logger.debug("Network boot question skipped: {}", e.toString());
                }
            }
        }
    }

    private void handle(DatagramPacket in, boolean direct) throws IOException {
        DhcpPacket q = DhcpPacket.parse(in.getData(), in.getLength());
        if (q == null) {
            return;
        }
        if (q.isMac()) {
            answerMac(q, in);
            return;
        }
        byte[] answer = answerFor(q, direct);
        if (answer == null) {
            return;
        }
        InetSocketAddress to = direct ? new InetSocketAddress(in.getAddress(), in.getPort())
                : new InetSocketAddress(BROADCAST, ports.client());
        logger.debug("Boot answer to {} (arch {}) via {}", q.macAddress(), q.arch(), to);
        (direct ? pxe : send).send(new DatagramPacket(answer, answer.length, to));
    }

    /**
     * A Mac started with the N key (or the Startup Disk window of macOS) already has its address and asks everybody:
     * first which images there are, then where the chosen one is. The answer goes straight to it.
     */
    private void answerMac(DhcpPacket q, DatagramPacket in) throws IOException {
        byte[] answer = answerForMac(q);
        if (answer == null) {
            return;
        }
        InetAddress to = q.ciaddr[0] != 0 ? InetAddress.getByAddress(q.ciaddr) : in.getAddress();
        if (to.isAnyLocalAddress()) {
            to = BROADCAST;
        }
        byte[] port = q.apple(5); // the Startup Disk window waits on a port of its own
        int back = port != null && port.length == 2 ? (port[0] & 0xff) << 8 | port[1] & 0xff : ports.client();
        logger.debug("Boot answer to the Mac {} ({}) via {}:{}", q.macAddress(), q.vendorClass(), to, back);
        send.send(new DatagramPacket(answer, answer.length, to, back == 0 ? ports.client() : back));
    }

    /** Package-private for the tests. */
    byte[] answerForMac(DhcpPacket q) {
        byte[] what = q.apple(DhcpPacket.BSDP_TYPE);
        if (q.type() != DhcpPacket.INFORM || what == null || what.length != 1 || !policy.answer(q.macAddress())) {
            return null; // also: a Mac that only wants an address
        }
        if (what[0] == DhcpPacket.BSDP_LIST) {
            return q.macAnswer(server.getAddress(), null);
        }
        byte[] chosen = q.apple(3); // the server it chose; another one may answer Macs too
        if (what[0] != DhcpPacket.BSDP_SELECT || chosen != null && !Arrays.equals(chosen, server.getAddress())) {
            return null;
        }
        return q.macAnswer(server.getAddress(), policy.macFile(q.macAddress()));
    }

    /** Package-private for the tests. */
    byte[] answerFor(DhcpPacket q, boolean direct) {
        String vendor = q.vendorClass();
        boolean http = vendor.startsWith("HTTPClient");
        if (!http && !vendor.startsWith("PXEClient")) {
            return null; // an ordinary device asking for an address: not ours
        }
        int type = q.type();
        if (direct ? type != DhcpPacket.REQUEST && type != DhcpPacket.INFORM : type != DhcpPacket.DISCOVER) {
            return null;
        }
        String file = bootFile(q, http);
        if (file == null || !policy.answer(q.macAddress())) {
            return null;
        }
        if (!direct && !http && !q.isIpxe() && q.isUefi()) {
            // UEFI firmware asks again on port 4011 when the first answer names no file. Naming it here already makes
            // some firmware (Intel NUC7, 2022) start over for ever without loading anything.
            file = "";
        }
        return q.bootAnswer(direct ? DhcpPacket.ACK : DhcpPacket.OFFER, server.getAddress(), file,
                http ? "HTTPClient" : "PXEClient");
    }

    private String bootFile(DhcpPacket q, boolean http) {
        if (q.isIpxe()) {
            return httpBase + "/autoexec.ipxe";
        }
        if (http) {
            return q.arch() == 16 ? httpBase + "/file/" + BootFiles.UEFI : null;
        }
        return switch (q.arch()) {
            case -1, 0 -> BootFiles.BIOS;
            case 7, 9 -> BootFiles.UEFI;
            default -> null; // 32-bit UEFI, ARM: no image for those
        };
    }

    @Override
    public void close() {
        closed = true;
        close(listen, send, pxe);
    }

    private static void close(DatagramSocket... sockets) {
        for (DatagramSocket s : sockets) {
            if (s != null) {
                s.close();
            }
        }
    }

    private static InetAddress address(int... b) {
        try {
            return InetAddress.getByAddress(new byte[] { (byte) b[0], (byte) b[1], (byte) b[2], (byte) b[3] });
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Wake-on-LAN through the office network card. */
    public static void wake(Inet4Address from, String mac) throws IOException {
        byte[] hw = java.util.HexFormat.of().parseHex(mac.replaceAll("[^0-9A-Fa-f]", ""));
        byte[] magic = new byte[6 + 16 * 6];
        java.util.Arrays.fill(magic, 0, 6, (byte) 0xff);
        for (int i = 0; i < 16; i++) {
            System.arraycopy(hw, 0, magic, 6 + i * 6, 6);
        }
        try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress(from, 0))) {
            socket.setBroadcast(true);
            for (int i = 0; i < 3; i++) {
                socket.send(new DatagramPacket(magic, magic.length, BROADCAST, 9));
            }
        }
    }
}
