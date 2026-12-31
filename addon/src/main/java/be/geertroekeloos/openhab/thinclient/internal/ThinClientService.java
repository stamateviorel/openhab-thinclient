package be.geertroekeloos.openhab.thinclient.internal;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.openhab.core.OpenHAB;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import be.geertroekeloos.openhab.thinclient.internal.pxe.BootFiles;
import be.geertroekeloos.openhab.thinclient.internal.pxe.ProxyDhcpServer;

/** What the Things, the boot pages, the web interface and SSH share. */
@Component(service = ThinClientService.class, immediate = true)
public class ThinClientService {
    /** Files of the thin client Linux that a starting PC may fetch. */
    static final Set<String> IMAGE_FILES = Set.of("vmlinuz", "initrd.img", "root.squashfs", "shimx64.efi");
    private static final int MAX_UNKNOWN = 50, MAX_EVENTS = 300;

    public record UnknownPc(String mac, String model, String serial, String ip, Instant first, Instant last) {
    }

    public record Event(Instant at, String client, String label, String event, String detail) {
    }

    public interface UnknownListener {
        void unknownPc(UnknownPc pc);

        void nowKnown(String mac);
    }

    private final Logger logger = LoggerFactory.getLogger(ThinClientService.class);
    private final Map<String, ClientHandler> clients = new ConcurrentHashMap<>();
    private final Map<String, UnknownPc> unknown = new LinkedHashMap<>();
    /** The start file each Mac got last, when, and whether it then came back for its start script. */
    private record MacStart(String file, Instant at, boolean worked) {
    }

    private final Map<String, MacStart> macs = new ConcurrentHashMap<>();
    private final Deque<Event> events = new ArrayDeque<>();
    private final Set<UnknownListener> listeners = new CopyOnWriteArraySet<>();
    /** Starts without the Secure Boot helper: a Mac has no Secure Boot, and that helper was not made for Apple's firmware. */
    private static final Pattern MAC_MODEL = Pattern.compile("(i?Mac|MacBook)[A-Za-z]*\\d+,\\d+");
    /** Where the installer puts the Linux: outside openHAB's data folder, whose back-ups would take it along each time. */
    private static final Path IMAGE = Path.of("/var/lib/openhab-thinclient/image");
    private final Path dir;
    private final SshService ssh;
    private final byte[] secret;
    private volatile ServerHandler server;

    @Activate
    public ThinClientService() throws IOException {
        this(Path.of(OpenHAB.getUserDataFolder(), "thinclient"));
    }

    ThinClientService(Path dir) throws IOException {
        this.dir = dir;
        Path keys = dir.resolve("keys");
        Files.createDirectories(keys);
        Files.setPosixFilePermissions(keys, PosixFilePermissions.fromString("rwx------"));
        ssh = new SshService(keys);
        Path s = keys.resolve("boot_secret");
        if (!Files.exists(s)) {
            byte[] b = new byte[32];
            new SecureRandom().nextBytes(b);
            SshService.writeSecret(s, HexFormat.of().formatHex(b));
        }
        secret = HexFormat.of().parseHex(Files.readString(s).trim());
    }

    // ------------------------------------------------------------------ Bluetooth

    /** What a PC is paired with, keys included, as the PC sent it. Only for that PC itself, never for the page. */
    String pairings(String mac) throws IOException {
        Path f = pairingsFile(mac);
        return Files.isRegularFile(f) ? Files.readString(f) : "{}";
    }

    synchronized void pairings(String mac, String json) throws IOException {
        Path f = pairingsFile(mac), next = f.resolveSibling(f.getFileName() + ".new");
        SshService.writeSecret(next, json);
        Files.move(next, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    void forgetPairings(String mac) {
        try {
            if (mac != null) {
                Files.deleteIfExists(pairingsFile(mac));
            }
        } catch (IOException e) {
            logger.warn("The Bluetooth pairings of {} could not be deleted: {}", mac, e.getMessage());
        }
    }

    private Path pairingsFile(String mac) {
        return dir.resolve("keys").resolve("bluetooth-" + mac.replace(":", "") + ".json");
    }

    @Deactivate
    public void deactivate() {
        ssh.close();
    }

    public SshService ssh() {
        return ssh;
    }

    public ServerHandler server() {
        return server;
    }

    void setServer(ServerHandler handler) {
        server = handler;
    }

    void clearServer(ServerHandler handler) {
        if (server == handler) {
            server = null;
        }
    }

    /** False when another Thing already has this MAC address. */
    boolean register(String mac, ClientHandler handler) {
        ClientHandler before = clients.putIfAbsent(mac, handler);
        if (before != null && before != handler) {
            return false;
        }
        synchronized (unknown) {
            unknown.remove(mac);
        }
        listeners.forEach(l -> l.nowKnown(mac));
        return true;
    }

    void unregister(String mac, ClientHandler handler) {
        clients.remove(mac, handler);
    }

    public ClientHandler client(String mac) {
        return mac == null ? null : clients.get(mac);
    }

    public Collection<ClientHandler> clients() {
        return List.copyOf(clients.values());
    }

    void changed() {
        ServerHandler s = server;
        if (s != null) {
            s.updateCounts(clients.values());
        }
    }

    // ------------------------------------------------------------------ PCs that are not registered

    public void addListener(UnknownListener l) {
        listeners.add(l);
        unknown().forEach(l::unknownPc);
    }

    public void removeListener(UnknownListener l) {
        listeners.remove(l);
    }

    void seenUnknown(String mac, String model, String serial, String ip) {
        UnknownPc pc;
        boolean isNew;
        synchronized (unknown) {
            UnknownPc before = unknown.remove(mac);
            isNew = before == null;
            pc = new UnknownPc(mac, pick(model, before == null ? "" : before.model()),
                    pick(serial, before == null ? "" : before.serial()), pick(ip, before == null ? "" : before.ip()),
                    before == null ? Instant.now() : before.first(), Instant.now());
            unknown.put(mac, pc);
            while (unknown.size() > MAX_UNKNOWN) {
                unknown.remove(unknown.keySet().iterator().next());
            }
        }
        if (isNew) {
            event(null, mac, "NEW_PC", pc.model());
            logger.info("A PC that is not registered asks to start from the network: {} {}", mac, pc.model());
            ServerHandler s = server;
            if (s != null) {
                s.newPc(mac);
            }
        }
        listeners.forEach(l -> l.unknownPc(pc));
    }

    private static String pick(String now, String before) {
        return now == null || now.isBlank() ? before : now;
    }

    public List<UnknownPc> unknown() {
        synchronized (unknown) {
            return new ArrayList<>(unknown.values());
        }
    }

    public void forgetUnknown(String mac) {
        synchronized (unknown) {
            unknown.remove(mac);
        }
        listeners.forEach(l -> l.nowKnown(mac));
    }

    // ------------------------------------------------------------------ history for the web page

    void event(String client, String label, String event, String detail) {
        synchronized (events) {
            events.addFirst(new Event(Instant.now(), client, label, event, detail == null ? "" : detail));
            while (events.size() > MAX_EVENTS) {
                events.removeLast();
            }
        }
    }

    public List<Event> events() {
        synchronized (events) {
            return new ArrayList<>(events);
        }
    }

    // ------------------------------------------------------------------ start scripts

    /**
     * Shows that a request comes from the PC that got its start script here. It needs no storage, so PCs that are
     * running keep reporting after openHAB restarts.
     */
    String newToken(String mac) {
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        String n = HexFormat.of().formatHex(nonce);
        return n + sign(mac, n);
    }

    boolean validToken(String mac, String token) {
        if (mac == null || token == null || token.length() != 88) {
            return false;
        }
        String n = token.substring(0, 24);
        return MessageDigest.isEqual(sign(mac, n).getBytes(StandardCharsets.US_ASCII),
                token.substring(24).getBytes(StandardCharsets.US_ASCII));
    }

    private String sign(String mac, String nonce) {
        try {
            Mac h = Mac.getInstance("HmacSHA256");
            h.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(h.doFinal((mac + "|" + nonce).getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Left by the installer, see ThinClientResource.startList. */
    Path startList() {
        return dir.resolve("start.json");
    }

    boolean mayAnswer(String mac) {
        ServerHandler s = server;
        // leaveAlone goes before everything: a PC that still starts from another server may already be known here
        return s != null && !leftAlone(s.settings()).contains(mac)
                && (clients.containsKey(mac) || s.settings().answerUnknown);
    }

    ProxyDhcpServer.Policy policy() {
        return new ProxyDhcpServer.Policy() {
            @Override
            public boolean answer(String mac) {
                return mayAnswer(mac);
            }

            @Override
            public String macFile(String mac) {
                return ThinClientService.this.macFile(mac, Instant.now());
            }
        };
    }

    /**
     * Which of the start files works differs per model of Mac, and one that does not simply hangs. So a Mac that never came
     * back for its start script gets the other one the next time; one that did keeps its own.
     */
    String macFile(String mac, Instant now) {
        ClientHandler c = clients.get(mac);
        MacStart before = macs.get(mac);
        if (before != null && before.at().plusSeconds(15).isAfter(now)) {
            return before.file(); // the same start, asked twice
        }
        String saved = c == null ? "" : c.macStart();
        String file;
        if (before != null && !before.worked()) {
            file = BootFiles.MAC.get((BootFiles.MAC.indexOf(before.file()) + 1) % BootFiles.MAC.size());
        } else {
            file = before != null ? before.file() : BootFiles.MAC.contains(saved) ? saved : BootFiles.MAC.get(0);
        }
        macs.put(mac, new MacStart(file, now, false));
        event(c == null ? null : c.getThing().getUID().getId(), c == null ? mac : c.getThing().getLabel(), "MAC_START",
                file);
        logger.info("The Mac {} starts from the network with {}", mac, file);
        return file;
    }

    private void macWorked(String mac, ClientHandler c) {
        MacStart m = macs.computeIfPresent(mac, (k, v) -> new MacStart(v.file(), v.at(), true));
        if (m != null && c != null) {
            c.macStart(m.file());
        }
    }

    static Set<String> leftAlone(ServerConfig c) {
        return Arrays.stream((c.leaveAlone == null ? "" : c.leaveAlone).split("[,;\\s]+"))
                .map(ThinClientConstants::mac).filter(m -> m != null).collect(Collectors.toSet());
    }

    /** First script of every PC: get an address, then ask openHAB what this PC is. */
    String firstScript() {
        ServerHandler s = server;
        String base = s == null ? "" : s.bootUrl();
        return """
                #!ipxe
                :again
                dhcp || goto wait
                chain --replace %s/boot.ipxe?mac=${netX/mac:hexhyp}&model=${product:uristring}&serial=${serial:uristring}&n=0 || goto wait
                :wait
                echo openHAB does not answer, trying again...
                sleep 5
                goto again
                """
                .formatted(base);
    }

    String bootScript(String mac, String model, String serial, String ip, int waited) {
        ServerHandler s = server;
        if (s == null) {
            return "#!ipxe\necho The thin client server in openHAB is off\nsleep 5\nexit\n";
        }
        String base = s.bootUrl();
        ClientHandler c = clients.get(mac);
        macWorked(mac, c);
        if (c == null) {
            seenUnknown(mac, model, serial, ip);
            int limit = s.settings().unknownWait;
            if (waited >= limit) {
                return "#!ipxe\necho Not a thin client, starting from the PC itself.\nexit\n";
            }
            return """
                    #!ipxe
                    echo
                    echo This PC is not registered yet:  %s
                    echo Add it in openHAB, page "Thin clients". It then starts by itself.
                    echo
                    prompt --key s --timeout 5000 Press s to start from the PC's own disk (%d s left) && exit ||
                    chain --replace %s/boot.ipxe?mac=%s&n=%d || exit
                    """
                    .formatted(mac, limit - waited, base, mac.replace(':', '-'), waited + 5);
        }
        if (!imageReady()) {
            c.trouble("no-image");
            return "#!ipxe\necho openHAB has no thin client image yet\nsleep 20\nchain --replace " + base
                    + "/boot.ipxe?mac=" + mac.replace(':', '-') + "&n=0\n";
        }
        c.booting(ip, model, serial);
        return """
                #!ipxe
                echo Starting %s ...
                kernel %s/image/vmlinuz initrd=initrd.img boot=live fetch=%s/image/root.squashfs BOOTIF=01-%s nn.server=%s nn.mac=%s nn.token=%s quiet splash loglevel=3 systemd.show_status=false vt.global_cursor_default=0 net.ifnames=0
                initrd %s/image/initrd.img
                %sboot
                """
                .formatted(c.asciiName(), base, base, mac.replace(':', '-'), base, mac, newToken(mac), base,
                        MAC_MODEL.matcher(model).matches() ? "" : "shim " + base + "/image/shimx64.efi ||\n");
    }

    // ------------------------------------------------------------------ files

    /** openHAB without that folder (a container): its data folder. */
    private Path images() {
        return Files.isReadable(IMAGE.resolve("version")) ? IMAGE : dir.resolve("image");
    }

    Path imageFile(String name) {
        return IMAGE_FILES.contains(name) ? images().resolve(name) : null;
    }

    boolean imageReady() {
        return IMAGE_FILES.stream().allMatch(f -> Files.isReadable(images().resolve(f)));
    }

    public String imageVersion() {
        try {
            return imageReady() ? Files.readString(images().resolve("version")).trim() : "";
        } catch (IOException e) {
            return "";
        }
    }

    byte[] tftp(String name, InetAddress client) throws IOException {
        return "autoexec.ipxe".equals(name) ? firstScript().getBytes(StandardCharsets.US_ASCII) : BootFiles.read(name);
    }

    public static Inet4Address ipv4(String text) throws IOException {
        if (text == null || !text.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            throw new IOException("'" + text + "' is not an IPv4 address");
        }
        return (Inet4Address) InetAddress.getByName(text);
    }
}
