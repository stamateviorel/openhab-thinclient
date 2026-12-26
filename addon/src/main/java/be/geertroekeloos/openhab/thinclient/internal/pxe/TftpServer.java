package be.geertroekeloos.openhab.thinclient.internal.pxe;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Read-only TFTP (RFC 1350 + blksize/tsize/timeout). It serves only what {@link Source} knows, never the disk. */
public class TftpServer implements AutoCloseable {

    public interface Source {
        byte[] get(String name, InetAddress client) throws IOException;
    }

    private static final int RETRIES = 6;

    private final Logger logger = LoggerFactory.getLogger(TftpServer.class);
    private final InetAddress address;
    private final Source source;
    private final DatagramSocket socket;
    private final ExecutorService workers = new ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> {
                Thread t = new Thread(r, "OH-binding-thinclient-tftp-send");
                t.setDaemon(true);
                return t;
            });
    private volatile boolean closed;

    public TftpServer(InetAddress address, int port, Source source) throws SocketException {
        this.address = address;
        this.source = source;
        DatagramSocket s = new DatagramSocket(null);
        try {
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(address, port));
        } catch (SocketException e) {
            s.close();
            throw e;
        }
        socket = s;
        Thread t = new Thread(this::loop, "OH-binding-thinclient-tftp");
        t.setDaemon(true);
        t.start();
    }

    public int port() {
        return socket.getLocalPort();
    }

    private void loop() {
        byte[] buffer = new byte[1024];
        while (!closed) {
            DatagramPacket in = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(in);
                String[] words = new String(in.getData(), 2, Math.max(0, in.getLength() - 2),
                        StandardCharsets.US_ASCII).split("\0");
                InetSocketAddress client = new InetSocketAddress(in.getAddress(), in.getPort());
                if (in.getLength() > 4 && in.getData()[0] == 0 && in.getData()[1] == 1 && words.length >= 2) {
                    workers.execute(() -> serve(client, words));
                }
            } catch (RejectedExecutionException e) {
                logger.debug("Too many boot downloads at once, the PC tries again by itself");
            } catch (IOException | RuntimeException e) {
                if (!closed) {
                    logger.debug("TFTP question skipped: {}", e.toString());
                }
            }
        }
    }

    private void serve(InetSocketAddress client, String[] words) {
        String name = words[0].replace('\\', '/').replaceFirst("^/+", "");
        try (DatagramSocket out = new DatagramSocket(new InetSocketAddress(address, 0))) {
            out.connect(client);
            byte[] data = source.get(name, client.getAddress());
            if (data == null) {
                logger.debug("TFTP {} asks for {}: not here", client.getAddress().getHostAddress(), name);
                out.send(error(1, "File not found"));
                return;
            }
            int block = 512;
            int timeout = 1000;
            Map<String, String> accepted = new LinkedHashMap<>();
            for (int i = 2; i + 1 < words.length; i += 2) {
                String key = words[i].toLowerCase(Locale.ROOT);
                try {
                    int value = Integer.parseInt(words[i + 1]);
                    switch (key) {
                        case "blksize" -> {
                            block = Math.max(8, Math.min(1468, value));
                            accepted.put(key, Integer.toString(block));
                        }
                        case "tsize" -> accepted.put(key, Integer.toString(data.length));
                        case "timeout" -> {
                            timeout = Math.max(1, Math.min(10, value)) * 1000;
                            accepted.put(key, words[i + 1]);
                        }
                        default -> {
                        }
                    }
                } catch (NumberFormatException e) {
                    // an option we do not know the value of is simply not confirmed
                }
            }
            out.setSoTimeout(timeout);
            if (!accepted.isEmpty()) {
                StringBuilder sb = new StringBuilder("\0\6");
                accepted.forEach((k, v) -> sb.append(k).append('\0').append(v).append('\0'));
                if (!sendAndWait(out, sb.toString().getBytes(StandardCharsets.US_ASCII), 0)) {
                    return; // the firmware only wanted the size, or it stopped
                }
            }
            for (int n = 1, pos = 0;; n++, pos += block) {
                int len = Math.min(block, data.length - pos);
                byte[] packet = new byte[4 + len];
                packet[1] = 3;
                packet[2] = (byte) (n >> 8);
                packet[3] = (byte) n;
                System.arraycopy(data, pos, packet, 4, len);
                if (!sendAndWait(out, packet, n & 0xffff)) {
                    return;
                }
                if (len < block) {
                    logger.debug("TFTP sent {} to {}", name, client.getAddress().getHostAddress());
                    return;
                }
            }
        } catch (IOException | RuntimeException e) {
            logger.debug("TFTP {} to {} stopped: {}", name, client.getAddress().getHostAddress(), e.toString());
        }
    }

    private boolean sendAndWait(DatagramSocket out, byte[] packet, int block) throws IOException {
        byte[] buffer = new byte[600];
        for (int attempt = 0; attempt < RETRIES && !closed; attempt++) {
            out.send(new DatagramPacket(packet, packet.length));
            long until = System.nanoTime() + out.getSoTimeout() * 1_000_000L;
            while (System.nanoTime() < until) {
                DatagramPacket in = new DatagramPacket(buffer, buffer.length);
                try {
                    out.receive(in);
                } catch (SocketTimeoutException e) {
                    break;
                }
                if (in.getLength() >= 4 && buffer[1] == 5) {
                    return false;
                }
                if (in.getLength() >= 4 && buffer[1] == 4
                        && (((buffer[2] & 0xff) << 8) | (buffer[3] & 0xff)) == block) {
                    return true;
                }
                // an old confirmation: keep waiting, never resend on it (that doubles all traffic)
            }
        }
        return false;
    }

    private static DatagramPacket error(int code, String text) {
        byte[] t = text.getBytes(StandardCharsets.US_ASCII);
        byte[] p = new byte[5 + t.length];
        p[1] = 5;
        p[3] = (byte) code;
        System.arraycopy(t, 0, p, 4, t.length);
        return new DatagramPacket(p, p.length);
    }

    @Override
    public void close() {
        closed = true;
        socket.close();
        workers.shutdownNow();
    }
}
