package be.geertroekeloos.openhab.thinclient.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletName;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletPattern;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import be.geertroekeloos.openhab.thinclient.internal.pxe.BootFiles;
import jakarta.servlet.Servlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * What a starting PC needs, without a login: a PC that starts has none. Settings and reports need the start token of
 * that PC; nothing here changes openHAB's configuration.
 */
@Component(service = Servlet.class, immediate = true)
@HttpWhiteboardServletName("thinclient-boot")
@HttpWhiteboardServletPattern(ThinClientConstants.BOOT_PATH + "/*")
public class BootServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private static final int MAX_REPORT = 16 * 1024;
    private static final int MAX_PAIRINGS = 256 * 1024;

    private final transient ThinClientService service;
    private final transient Gson gson = new Gson();

    @Activate
    public BootServlet(@Reference ThinClientService service) {
        this.service = service;
    }

    @Override
    protected void doGet(HttpServletRequest q, HttpServletResponse a) throws IOException {
        String path = q.getPathInfo() == null ? "" : q.getPathInfo();
        a.setHeader("Cache-Control", "no-store");
        a.setHeader("X-Content-Type-Options", "nosniff");
        if ("/autoexec.ipxe".equals(path)) {
            text(a, service.firstScript());
        } else if ("/boot.ipxe".equals(path)) {
            String mac = ThinClientConstants.mac(q.getParameter("mac"));
            if (mac == null) {
                a.sendError(HttpServletResponse.SC_BAD_REQUEST);
                return;
            }
            text(a, service.bootScript(mac, clean(q.getParameter("model")), clean(q.getParameter("serial")),
                    q.getRemoteAddr(), number(q.getParameter("n"))));
        } else if (path.startsWith("/file/")) {
            byte[] data = BootFiles.read(path.substring(6));
            if (data == null) {
                a.sendError(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            a.setContentType("application/efi");
            a.setContentLength(data.length);
            a.getOutputStream().write(data);
        } else if (path.startsWith("/image/")) {
            image(path.substring(7), a);
        } else if ("/settings".equals(path)) {
            ClientHandler c = known(q.getParameter("mac"), q.getHeader("X-Start-Token"));
            if (c == null) {
                a.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            json(a, c.settings());
        } else if ("/bluetooth".equals(path)) {
            String mac = ThinClientConstants.mac(q.getParameter("mac"));
            if (known(mac, q.getHeader("X-Start-Token")) == null) {
                a.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            json(a, gson.fromJson(service.pairings(mac), JsonObject.class));
        } else {
            a.sendError(HttpServletResponse.SC_NOT_FOUND);
        }
    }

    @Override
    protected void doPost(HttpServletRequest q, HttpServletResponse a) throws IOException {
        boolean pairings = "/bluetooth".equals(q.getPathInfo());
        if (!pairings && !"/report".equals(q.getPathInfo())) {
            a.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        ClientHandler c = known(q.getParameter("mac"), q.getHeader("X-Start-Token"));
        if (c == null) {
            a.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        int max = pairings ? MAX_PAIRINGS : MAX_REPORT;
        byte[] body = q.getInputStream().readNBytes(max + 1);
        try {
            JsonObject r = body.length > max ? null
                    : gson.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class);
            if (r == null) {
                a.sendError(HttpServletResponse.SC_BAD_REQUEST);
                return;
            }
            JsonObject answer = new JsonObject();
            if (pairings) {
                service.pairings(ThinClientConstants.mac(q.getParameter("mac")), gson.toJson(r));
                json(a, answer);
                return;
            }
            answer.addProperty("settings", c.report(r, q.getRemoteAddr()));
            answer.addProperty("now", System.currentTimeMillis()); // the PC sets its clock by it
            json(a, answer);
        } catch (JsonParseException e) {
            a.sendError(HttpServletResponse.SC_BAD_REQUEST);
        }
    }

    private ClientHandler known(String rawMac, String token) {
        String mac = ThinClientConstants.mac(rawMac);
        return service.validToken(mac, token) ? service.client(mac) : null;
    }

    private void image(String name, HttpServletResponse a) throws IOException {
        Path file = service.imageFile(name);
        if (file == null || !Files.isReadable(file)) {
            a.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        a.setContentType("application/octet-stream");
        a.setContentLengthLong(Files.size(file));
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[256 * 1024];
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                a.getOutputStream().write(buffer, 0, n);
            }
        }
    }

    private void json(HttpServletResponse a, JsonObject o) throws IOException {
        a.setContentType("application/json");
        a.setCharacterEncoding("UTF-8");
        a.getWriter().write(gson.toJson(o));
    }

    private static void text(HttpServletResponse a, String s) throws IOException {
        a.setContentType("text/plain");
        a.setCharacterEncoding("US-ASCII");
        a.getWriter().write(s);
    }

    private static String clean(String s) {
        String t = s == null ? "" : s.replaceAll("[^\\x20-\\x7e]", "").trim();
        return t.length() > 80 ? t.substring(0, 80) : t;
    }

    private static int number(String s) {
        return s != null && s.matches("\\d{1,6}") ? Integer.parseInt(s) : 0;
    }
}
