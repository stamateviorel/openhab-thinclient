package be.geertroekeloos.openhab.thinclient.internal;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeRequest;
import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeResponse;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.openhab.core.auth.Role;
import org.openhab.core.io.websocket.WebSocketAdapter;
import org.openhab.core.thing.Thing;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import jakarta.ws.rs.core.SecurityContext;

/** The SSH window of the web page: /ws/thinclient-terminal?client=..., administrators only. */
@Component(service = WebSocketAdapter.class, immediate = true)
public class TerminalAdapter implements WebSocketAdapter {
    private static final Gson GSON = new Gson();
    private final ThinClientService service;

    @Activate
    public TerminalAdapter(@Reference ThinClientService service) {
        this.service = service;
    }

    @Override
    public String getId() {
        return "thinclient-terminal";
    }

    @Override
    public Object createWebSocket(JettyServerUpgradeRequest q, JettyServerUpgradeResponse a, SecurityContext who) {
        ClientHandler c = client(service, q, a, who, "SSH window");
        return c == null ? null : new Terminal(service.ssh(), c.address(), c.hostKey());
    }

    /** The PC that was asked for, when an administrator asks; otherwise null, and the page has its answer. */
    static ClientHandler client(ThinClientService service, JettyServerUpgradeRequest q, JettyServerUpgradeResponse a,
            SecurityContext who, String what) {
        Logger log = LoggerFactory.getLogger(TerminalAdapter.class);
        try {
            if (!who.isUserInRole(Role.ADMIN)) {
                a.sendForbidden("Admin role required.");
                return null;
            }
            List<String> ids = q.getParameterMap().get("client");
            String id = ids == null || ids.isEmpty() ? "" : ids.get(0);
            for (ClientHandler c : service.clients()) {
                Thing t = c.getThing();
                if (t.getUID().getId().equals(id)) {
                    log.info("{} to {} opened by {}", what, t.getLabel(),
                            who.getUserPrincipal() == null ? "?" : who.getUserPrincipal().getName());
                    return c;
                }
            }
            a.sendForbidden("Unknown thin client");
        } catch (IOException e) {
            log.debug("{} refused: {}", what, e.toString());
        }
        return null;
    }

    @WebSocket
    public static class Terminal {
        private final SshService ssh;
        private final String ip;
        private final String hostKey;
        /** Everything of one window in order, and never on Jetty's own threads: SSH may block. */
        private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "OH-binding-thinclient-terminal");
            t.setDaemon(true);
            return t;
        });
        private volatile Session session;
        private volatile SshService.Terminal terminal;
        private volatile boolean closed;

        Terminal(SshService ssh, String ip, String hostKey) {
            this.ssh = ssh;
            this.ip = ip;
            this.hostKey = hostKey;
        }

        @OnWebSocketOpen
        public void onOpen(Session s) {
            session = s;
            worker.execute(() -> {
                try {
                    SshService.Terminal t = ssh.terminal(ip, hostKey, 100, 30, new ToPage(s));
                    terminal = t;
                    t.onClose(() -> s.close(1000, "closed", Callback.NOOP));
                    if (closed) {
                        t.close();
                    }
                } catch (IOException | RuntimeException e) {
                    s.close(4000, cut(e.getMessage()), Callback.NOOP);
                }
            });
        }

        static String cut(String s) {
            String t = s == null ? "no connection" : s.replaceAll("[^\\x20-\\x7e]", " ");
            return t.length() > 100 ? t.substring(0, 100) : t;
        }

        @OnWebSocketMessage
        public void onText(String message) {
            if ("{}".equals(message) || closed) {
                return; // keeps the connection open
            }
            try {
                JsonObject o = GSON.fromJson(message, JsonObject.class);
                worker.execute(() -> {
                    SshService.Terminal t = terminal;
                    if (t == null || o == null) {
                        return;
                    }
                    try {
                        if (o.has("type")) {
                            t.type(o.get("type").getAsString());
                        } else if (o.has("cols") && o.has("rows")) {
                            t.resize(Math.clamp(o.get("cols").getAsInt(), 10, 500),
                                    Math.clamp(o.get("rows").getAsInt(), 5, 200));
                        }
                    } catch (IOException | RuntimeException e) {
                        Session s = session;
                        if (s != null) {
                            s.close(4000, cut(e.getMessage()), Callback.NOOP);
                        }
                    }
                });
            } catch (JsonParseException e) {
                // not ours
            }
        }

        @OnWebSocketError
        public void onError(Throwable cause) {
            end();
        }

        @OnWebSocketClose
        public void onClose(int code, String reason) {
            end();
        }

        private void end() {
            closed = true;
            SshService.Terminal t = terminal;
            if (t != null) {
                t.close();
            }
            worker.shutdown();
        }
    }

    /** Waits for each piece to be sent, so a flood of output slows the PC down instead of filling openHAB's memory. */
    static final class ToPage extends OutputStream {
        private final Session session;

        ToPage(Session session) {
            this.session = session;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[] { (byte) b }, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            Callback.Completable done = new Callback.Completable();
            session.sendBinary(ByteBuffer.wrap(b.clone(), off, len), done);
            try {
                done.get(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            } catch (Exception e) {
                throw new IOException(e);
            }
        }
    }
}
