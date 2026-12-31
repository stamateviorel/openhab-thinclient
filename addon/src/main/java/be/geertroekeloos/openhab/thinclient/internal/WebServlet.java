package be.geertroekeloos.openhab.thinclient.internal;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletName;
import org.osgi.service.servlet.whiteboard.propertytypes.HttpWhiteboardServletPattern;

import jakarta.servlet.Servlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** The management page. It holds no data: that comes from {@link ThinClientResource}, for administrators only. */
@Component(service = Servlet.class, immediate = true)
@HttpWhiteboardServletName("thinclient-web")
@HttpWhiteboardServletPattern(ThinClientConstants.WEB_PATH + "/*")
public class WebServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;
    private static final Set<String> FILES = Set.of("index.html", "app.js", "screens.js", "bluetooth.js", "words.js", "style.css", "xterm.js", "xterm.css",
            "addon-fit.js", "novnc.js", "inter.woff2", "inter-ext.woff2", "mark.png", "icon.png");
    private static final Map<String, String> TYPES = Map.of("html", "text/html", "js", "text/javascript", "css", "text/css",
            "woff2", "font/woff2", "png", "image/png");

    @Override
    protected void doGet(HttpServletRequest q, HttpServletResponse a) throws IOException {
        String name = q.getPathInfo() == null ? "" : q.getPathInfo().substring(1);
        if (name.isEmpty()) {
            a.sendRedirect(ThinClientConstants.WEB_PATH + "/index.html"
                    + (q.getQueryString() == null ? "" : "?" + q.getQueryString()));
            return;
        }
        if (!FILES.contains(name)) {
            a.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        a.setContentType(TYPES.get(name.substring(name.lastIndexOf('.') + 1)));
        a.setCharacterEncoding("UTF-8");
        a.setHeader("Cache-Control", name.endsWith(".woff2") ? "max-age=2592000" : "no-cache");
        a.setHeader("X-Content-Type-Options", "nosniff");
        a.setHeader("Content-Security-Policy",
                "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; connect-src 'self' ws: wss:; frame-ancestors 'self'");
        try (InputStream in = WebServlet.class.getResourceAsStream("/web/" + name)) {
            if (in == null) {
                a.sendError(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            in.transferTo(a.getOutputStream());
        }
    }
}
