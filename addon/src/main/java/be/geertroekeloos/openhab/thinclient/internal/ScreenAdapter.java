package be.geertroekeloos.openhab.thinclient.internal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeRequest;
import org.eclipse.jetty.ee10.websocket.server.JettyServerUpgradeResponse;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.openhab.core.io.websocket.WebSocketAdapter;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import jakarta.ws.rs.core.SecurityContext;

/**
 * The screen of a PC in the web page: /ws/thinclient-screen?client=..., administrators only. The bytes are VNC; the PC
 * shares its screen only through this SSH connection and shows that somebody is watching.
 */
@Component(service = WebSocketAdapter.class, immediate = true)
public class ScreenAdapter implements WebSocketAdapter {
    private final ThinClientService service;

    @Activate
    public ScreenAdapter(@Reference ThinClientService service) {
        this.service = service;
    }

    @Override
    public String getId() {
        return "thinclient-screen";
    }

    @Override
    public Object createWebSocket(JettyServerUpgradeRequest q, JettyServerUpgradeResponse a, SecurityContext who) {
        ClientHandler c = TerminalAdapter.client(service, q, a, who, "Screen");
        return c == null ? null : new Screen(service.ssh(), c.address(), c.hostKey());
    }

    @WebSocket
    public static class Screen {
        /** The page has its own words for these. */
        private static final int NO_CONNECTION = 4000, OLD_IMAGE = 4001, NO_SCREEN = 4002;
        private final SshService ssh;
        private final String ip;
        private final String hostKey;
        private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "OH-binding-thinclient-screen");
            t.setDaemon(true);
            return t;
        });
        private volatile Session session;
        private volatile SshService.Pipe pipe;
        private volatile boolean closed;

        Screen(SshService ssh, String ip, String hostKey) {
            this.ssh = ssh;
            this.ip = ip;
            this.hostKey = hostKey;
        }

        @OnWebSocketOpen
        public void onOpen(Session s) {
            session = s;
            worker.execute(() -> {
                try {
                    SshService.Pipe p = ssh.pipe(ip, hostKey, "nn-thin view", new TerminalAdapter.ToPage(s));
                    pipe = p;
                    p.onClose(exit -> {
                        if (exit == null || exit == 0) {
                            s.close(1000, "closed", Callback.NOOP);
                        } else { // 2: an image from before the screen, its nn-thin does not know the word
                            s.close(exit == 2 ? OLD_IMAGE : NO_SCREEN, "", Callback.NOOP);
                        }
                    });
                    if (closed) {
                        p.close();
                    }
                } catch (IOException | RuntimeException e) {
                    s.close(NO_CONNECTION, TerminalAdapter.Terminal.cut(e.getMessage()), Callback.NOOP);
                }
            });
        }

        /** Mouse and keyboard. */
        @OnWebSocketMessage
        public void onBinary(ByteBuffer data, Callback done) {
            byte[] b = new byte[data.remaining()];
            data.get(b);
            done.succeed();
            try {
                worker.execute(() -> {
                    SshService.Pipe p = pipe;
                    if (p == null) {
                        return;
                    }
                    try {
                        p.send(b);
                    } catch (IOException | RuntimeException e) {
                        Session s = session;
                        if (s != null) {
                            s.close(NO_CONNECTION, TerminalAdapter.Terminal.cut(e.getMessage()), Callback.NOOP);
                        }
                    }
                });
            } catch (RejectedExecutionException e) {
                // the page is going away
            }
        }

        @OnWebSocketMessage
        public void onText(String message) {
            // {}: keeps the connection open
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
            SshService.Pipe p = pipe;
            if (p != null) {
                p.close();
            }
            worker.shutdown();
        }
    }
}
