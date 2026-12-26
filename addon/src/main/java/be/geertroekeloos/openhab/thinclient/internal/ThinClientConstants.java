package be.geertroekeloos.openhab.thinclient.internal;

import java.util.Locale;
import java.util.Set;

import org.openhab.core.thing.ThingTypeUID;

public final class ThinClientConstants {
    public static final String BINDING_ID = "thinclient";
    public static final ThingTypeUID SERVER = new ThingTypeUID(BINDING_ID, "server");
    public static final ThingTypeUID CLIENT = new ThingTypeUID(BINDING_ID, "client");
    public static final Set<ThingTypeUID> TYPES = Set.of(SERVER, CLIENT);

    public static final String BOOT_PATH = "/thinclient-boot";
    public static final String WEB_PATH = "/thinclient";

    public static final String CH_POWER = "power";
    public static final String CH_STATE = "state";
    public static final String CH_CONNECTED = "connected";
    public static final String CH_COMMAND = "command";
    public static final String CH_MESSAGE = "message";
    public static final String CH_STARTED = "started";
    public static final String CH_LOAD = "load";
    public static final String CH_MEMORY = "memory";
    public static final String CH_TEMPERATURE = "temperature";
    public static final String CH_EVENT = "event";
    public static final String CH_ONLINE_COUNT = "online-count";
    public static final String CH_CONNECTED_COUNT = "connected-count";

    private ThinClientConstants() {
    }

    /** "02-00-00-00-00-2A" and friends to "02:00:00:00:00:2a"; null when it is not a MAC address. */
    public static String mac(String raw) {
        String hex = raw == null ? "" : raw.replaceAll("[:\\-. ]", "").toLowerCase(Locale.ROOT);
        return hex.matches("[0-9a-f]{12}") ? hex.replaceAll("(..)(?!$)", "$1:") : null;
    }
}
