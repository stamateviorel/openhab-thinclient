package be.geertroekeloos.openhab.thinclient.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A Windows PC someone may choose on the login screen. In the settings: "name = address[:port] [user]; name = ...". */
public record WindowsPc(String name, String host, int port, String user) {
    private static final Pattern ONE = Pattern
            .compile("\\s*([^=]{1,60}?)\\s*=\\s*([A-Za-z0-9._-]{1,253})(?::(\\d{1,5}))?(?:\\s+(.{1,100}?))?\\s*");

    /** Null when something in the list cannot be understood. */
    public static List<WindowsPc> all(String text) {
        List<WindowsPc> out = new ArrayList<>();
        for (String s : (text == null ? "" : text).split(";")) {
            if (s.isBlank()) {
                continue;
            }
            Matcher m = ONE.matcher(s);
            int port = !m.matches() ? 0 : m.group(3) == null ? 3389 : Integer.parseInt(m.group(3));
            if (port < 1 || port > 65535) {
                return null;
            }
            out.add(new WindowsPc(m.group(1), m.group(2), port, m.group(4) == null ? "" : m.group(4)));
        }
        return out;
    }
}
