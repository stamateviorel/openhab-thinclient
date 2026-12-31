package be.geertroekeloos.openhab.thinclient.internal;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

/**
 * How the screens of a PC stand: [{"id":"DP-1","x":0,"y":0,"mode":"1920x1080","scale":100,"rotate":"normal","main":true,"on":true}].
 * Without mode or scale the PC chooses. The PC itself makes sure that the screens fit together (image: usr/lib/thinclient/screens).
 */
final class Layout {
    private static final Set<String> TURNS = Set.of("normal", "left", "right", "inverted");

    private static final class Screen {
        String id;
        int x, y;
        String mode;
        Integer scale;
        String rotate;
        boolean main;
        boolean on = true;
    }

    private Layout() {
    }

    /** The same text in our own spelling; null when it is not a layout. */
    static String clean(String text) {
        if (text.isBlank()) {
            return "";
        }
        try {
            List<Screen> all = text.length() > 4000 ? null
                    : new Gson().fromJson(text, new TypeToken<List<Screen>>() {
                    }.getType());
            Set<String> ids = new HashSet<>();
            int mains = 0;
            if (all == null || all.size() > 8) {
                return null;
            }
            for (Screen s : all) {
                if (s == null || s.id == null || !s.id.matches("[A-Za-z0-9._-]{1,30}") || !ids.add(s.id)
                        || Math.abs(s.x) > 32000 || Math.abs(s.y) > 32000
                        || s.mode != null && !s.mode.matches("\\d{3,5}x\\d{3,5}")
                        || s.scale != null && (s.scale < 100 || s.scale > 300)
                        || s.rotate != null && !TURNS.contains(s.rotate)) {
                    return null;
                }
                mains += s.main ? 1 : 0;
            }
            return mains > 1 ? null : all.isEmpty() ? "" : new Gson().toJson(all);
        } catch (JsonParseException e) {
            return null;
        }
    }
}
