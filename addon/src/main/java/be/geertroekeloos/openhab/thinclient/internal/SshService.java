package be.geertroekeloos.openhab.thinclient.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.function.Consumer;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.AttributeRepository;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * SSH from openHAB to the thin clients: one key made here, accepted by every thin client. The PC's own key is checked
 * against the one it reported at start, so a command never goes to another machine on the same address.
 */
public class SshService implements AutoCloseable {
    private static final AttributeRepository.AttributeKey<String> HOST_KEY = new AttributeRepository.AttributeKey<>();
    private static final Duration CONNECT = Duration.ofSeconds(8);
    private static final int MAX_OUTPUT = 256 * 1024;

    public record Result(int exit, String output) {
    }

    private final Logger logger = LoggerFactory.getLogger(SshService.class);
    private final KeyPair key;
    private SshClient client;

    public SshService(Path keyDir) throws IOException {
        key = loadOrCreate(keyDir);
    }

    public String publicKey() {
        return PublicKeyEntry.toString(key.getPublic()) + " openhab-thinclient";
    }

    private static KeyPair loadOrCreate(Path dir) throws IOException {
        Path priv = dir.resolve("ssh_key.pk8");
        Path pub = dir.resolve("ssh_key.pub");
        try {
            KeyFactory kf = KeyFactory.getInstance("EC");
            if (Files.exists(priv) && Files.exists(pub)) {
                return new KeyPair(
                        kf.generatePublic(
                                new X509EncodedKeySpec(Base64.getDecoder().decode(Files.readString(pub).trim()))),
                        kf.generatePrivate(
                                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(Files.readString(priv).trim()))));
            }
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair k = g.generateKeyPair();
            writeSecret(priv, Base64.getEncoder().encodeToString(k.getPrivate().getEncoded()));
            Files.writeString(pub, Base64.getEncoder().encodeToString(k.getPublic().getEncoded()));
            return k;
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("SSH key in " + dir + " is unusable: " + e.getMessage(), e);
        }
    }

    static void writeSecret(Path file, String text) throws IOException {
        Files.deleteIfExists(file);
        Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(file, text, StandardOpenOption.WRITE);
    }

    private synchronized SshClient client() {
        if (client == null) {
            SshClient c = SshClient.setUpDefaultClient();
            c.setServerKeyVerifier((session, address, hostKey) -> {
                AttributeRepository context = session.getConnectionContext();
                String expected = context == null ? null : context.getAttribute(HOST_KEY);
                boolean same = expected != null && expected.equals(PublicKeyEntry.toString(hostKey));
                if (!same) {
                    logger.warn("SSH to {} refused: this is not the thin client that reported from there", address);
                }
                return same;
            });
            c.setKeyIdentityProvider(KeyPairProvider.wrap(List.of(key)));
            c.start();
            client = c;
        }
        return client;
    }

    private ClientSession open(String ip, String hostKey) throws IOException {
        if (ip == null || ip.isBlank() || hostKey == null || hostKey.isBlank()) {
            throw new IOException("the PC is not running");
        }
        ClientSession s = client().connect("root", ip, 22, AttributeRepository.ofKeyValuePair(HOST_KEY, hostKey), null)
                .verify(CONNECT).getSession();
        try {
            s.auth().verify(CONNECT);
            return s;
        } catch (IOException e) {
            s.close(true);
            throw e;
        }
    }

    public Result run(String ip, String hostKey, String command, Duration limit) throws IOException {
        try (ClientSession s = open(ip, hostKey); ChannelExec ch = s.createExecChannel(command)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            OutputStream capped = new OutputStream() {
                @Override
                public synchronized void write(int b) {
                    if (out.size() < MAX_OUTPUT) {
                        out.write(b);
                    }
                }
            };
            ch.setOut(capped);
            ch.setErr(capped);
            ch.open().verify(CONNECT);
            boolean timedOut = ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), limit)
                    .contains(ClientChannelEvent.TIMEOUT);
            Integer exit = ch.getExitStatus();
            String text;
            synchronized (capped) {
                text = out.toString(StandardCharsets.UTF_8);
            }
            return new Result(timedOut ? 124 : exit == null ? 0 : exit, text);
        }
    }

    /** A live terminal; closing it closes the connection too. */
    public final class Terminal implements AutoCloseable {
        private final ClientSession session;
        private final ChannelShell shell;

        Terminal(ClientSession session, ChannelShell shell) {
            this.session = session;
            this.shell = shell;
        }

        public void type(String text) throws IOException {
            OutputStream in = shell.getInvertedIn();
            in.write(text.getBytes(StandardCharsets.UTF_8));
            in.flush();
        }

        public void resize(int cols, int rows) throws IOException {
            shell.sendWindowChange(cols, rows);
        }

        public void onClose(Runnable r) {
            shell.addCloseFutureListener(f -> r.run());
        }

        @Override
        public void close() {
            shell.close(true);
            session.close(true);
        }
    }

    public Terminal terminal(String ip, String hostKey, int cols, int rows, OutputStream screen) throws IOException {
        ClientSession s = open(ip, hostKey);
        try {
            ChannelShell sh = s.createShellChannel();
            sh.setPtyType("xterm-256color");
            sh.setPtyColumns(cols);
            sh.setPtyLines(rows);
            sh.setOut(screen);
            sh.setErr(screen);
            sh.open().verify(CONNECT);
            return new Terminal(s, sh);
        } catch (IOException | RuntimeException e) {
            s.close(true);
            throw e;
        }
    }

    /** A program on the PC with its input and output, as bytes; closing it closes the connection too. */
    public final class Pipe implements AutoCloseable {
        private final ClientSession session;
        private final ChannelExec program;

        Pipe(ClientSession session, ChannelExec program) {
            this.session = session;
            this.program = program;
        }

        public void send(byte[] data) throws IOException {
            OutputStream in = program.getInvertedIn();
            in.write(data);
            in.flush();
        }

        /** Tells the exit code when the program ends; null when the connection was lost. */
        public void onClose(Consumer<Integer> r) {
            program.addCloseFutureListener(f -> r.accept(program.getExitStatus()));
        }

        @Override
        public void close() {
            program.close(true);
            session.close(true);
        }
    }

    public Pipe pipe(String ip, String hostKey, String command, OutputStream out) throws IOException {
        ClientSession s = open(ip, hostKey);
        try {
            ChannelExec ch = s.createExecChannel(command);
            ch.setOut(out);
            ch.setErr(OutputStream.nullOutputStream());
            ch.open().verify(CONNECT);
            return new Pipe(s, ch);
        } catch (IOException | RuntimeException e) {
            s.close(true);
            throw e;
        }
    }

    @Override
    public synchronized void close() {
        if (client != null) {
            client.stop();
            client = null;
        }
    }
}
