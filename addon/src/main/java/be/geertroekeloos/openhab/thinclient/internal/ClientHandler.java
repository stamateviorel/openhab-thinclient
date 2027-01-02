package be.geertroekeloos.openhab.thinclient.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.thing.binding.ThingHandlerService;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import be.geertroekeloos.openhab.thinclient.actions.ThinClientActions;
import be.geertroekeloos.openhab.thinclient.internal.pxe.ProxyDhcpServer;

/** One thin client. */
public class ClientHandler extends BaseThingHandler {
    /** The PC reports every 15 s; after three missed reports it is off. */
    private static final Duration SILENT = Duration.ofSeconds(50);
    /** Loading the image over a slow line may take a while before the first report. */
    private static final Duration BOOT_LIMIT = Duration.ofMinutes(5);
    private static final String ASLEEP = "asleep";
    private static final Gson GSON = new Gson();

    private final Logger logger = LoggerFactory.getLogger(ClientHandler.class);
    private final ThinClientService service;
    /** What the page may ask the PC's Bluetooth to do. */
    private static final Pattern BLUETOOTH = Pattern.compile("scan|stop|(pair|connect|forget) [0-9A-F]{2}(:[0-9A-F]{2}){5}");
    private volatile ClientConfig config = new ClientConfig();
    private volatile String mac;
    private volatile String state = "off";
    private volatile String detail = "";
    private volatile String ip = "";
    private volatile String hostKey = "";
    private volatile Instant last = Instant.EPOCH;
    private volatile Instant bootAsked = Instant.EPOCH;
    private volatile JsonObject report = new JsonObject();
    private Future<?> watch;

    public ClientHandler(Thing thing, ThinClientService service) {
        super(thing);
        this.service = service;
    }

    @Override
    public void initialize() {
        config = getConfigAs(ClientConfig.class);
        String m = ThinClientConstants.mac(config.mac);
        if (m == null) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, "@text/offline.bad-mac");
            return;
        }
        if (!service.register(m, this)) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, "@text/offline.same-mac");
            return;
        }
        mac = m;
        if (getThing().getProperties().containsKey(ASLEEP)) {
            state = "asleep"; // a sleeping PC tells nothing, so after a restart of openHAB it would count as off
        }
        updateStatus(ThingStatus.UNKNOWN);
        watch = scheduler.scheduleWithFixedDelay(this::watch, 20, 10, TimeUnit.SECONDS);
    }

    @Override
    public void dispose() {
        Future<?> w = watch;
        if (w != null) {
            w.cancel(true);
        }
        String m = mac;
        if (m != null) {
            service.unregister(m, this);
        }
        mac = null;
    }

    @Override
    public Collection<Class<? extends ThingHandlerService>> getServices() {
        return List.of(ThinClientActions.class);
    }

    // ------------------------------------------------------------------ what the PC tells

    void booting(String from, String model, String serial) {
        bootAsked = Instant.now();
        ip = from;
        hostKey = "";
        setProperty(Thing.PROPERTY_MODEL_ID, model);
        setProperty(Thing.PROPERTY_SERIAL_NUMBER, serial);
        change("starting", "");
        updateStatus(ThingStatus.ONLINE);
        updateState(ThinClientConstants.CH_POWER, OnOffType.ON);
    }

    /** The start file that worked on this Mac; empty for other PCs. */
    String macStart() {
        return getThing().getProperties().getOrDefault("macStart", "");
    }

    void macStart(String file) {
        setProperty("macStart", file);
    }

    void trouble(String what) {
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, "@text/online." + what);
    }

    /** Returns the fingerprint of the current settings, so the PC fetches them again after a change. */
    String report(JsonObject r, String from) {
        last = Instant.now();
        for (String k : List.of("monitors", "hw", "sleepTest", "bluetooth")) { // still worth seeing when the PC is off or asleep
            if (!r.has(k) && report.has(k)) {
                r.add(k, report.get(k));
            }
        }
        report = r;
        ip = from;
        String key = text(r, "hostKey");
        if (!key.isEmpty()) {
            hostKey = key;
        }
        String s = text(r, "state");
        if ("off".equals(s)) {
            goOff("off");
            return settingsHash();
        }
        if ("asleep".equals(s)) {
            goOff("asleep");
            return settingsHash();
        }
        change(s.isEmpty() ? "ready" : s, text(r, "detail"));
        updateStatus(ThingStatus.ONLINE);
        updateState(ThinClientConstants.CH_POWER, OnOffType.ON);
        setProperty("ipAddress", from);
        setProperty(Thing.PROPERTY_FIRMWARE_VERSION, text(r, "image"));
        setProperty(Thing.PROPERTY_MODEL_ID, text(r, "model"));
        setProperty("screens", text(r, "screens"));
        double up = number(r, "uptime");
        if (up > 0) {
            // whole minutes, otherwise the start time "changes" by a second with every report
            Instant started = Instant.now().minusSeconds((long) up);
            started = Instant.ofEpochSecond((started.getEpochSecond() + 30) / 60 * 60);
            updateState(ThinClientConstants.CH_STARTED, new DateTimeType(started.atZone(ZoneId.systemDefault())));
        }
        updateState(ThinClientConstants.CH_LOAD, new QuantityType<>(Math.round(number(r, "load")), Units.PERCENT));
        updateState(ThinClientConstants.CH_MEMORY, new QuantityType<>(Math.round(number(r, "memory")), Units.PERCENT));
        double t = number(r, "temperature");
        updateState(ThinClientConstants.CH_TEMPERATURE,
                t > 0 ? new QuantityType<>(Math.round(t), SIUnits.CELSIUS) : UnDefType.UNDEF);
        return settingsHash();
    }

    private void watch() {
        Instant now = Instant.now();
        boolean loading = "starting".equals(state) && bootAsked.plus(BOOT_LIMIT).isAfter(now);
        if (!loading && !"asleep".equals(state) && last.plus(SILENT).isBefore(now) && (!"off".equals(state)
                || getThing().getStatus() == ThingStatus.UNKNOWN)) {
            goOff("off");
        } else if ("asleep".equals(state) && getThing().getStatus() == ThingStatus.UNKNOWN) {
            goOff("asleep"); // the boot server was away for a moment
        }
    }

    /**
     * off or asleep. The Thing stays ONLINE: that is normal for a PC and no fault, and rules that watch for Things that
     * are OFFLINE must not report it. The items Power and State tell whether the PC is on.
     */
    private void goOff(String how) {
        hostKey = ""; // told again with the first report
        change(how, "");
        updateStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE, "@text/offline." + how);
        updateState(ThinClientConstants.CH_POWER, OnOffType.OFF);
        updateState(ThinClientConstants.CH_LOAD, UnDefType.UNDEF);
        updateState(ThinClientConstants.CH_MEMORY, UnDefType.UNDEF);
        updateState(ThinClientConstants.CH_TEMPERATURE, UnDefType.UNDEF);
    }

    private synchronized void change(String now, String why) {
        String before = state;
        String whyBefore = detail;
        state = now;
        detail = why;
        if (ASLEEP.equals(now) != getThing().getProperties().containsKey(ASLEEP)) {
            updateProperty(ASLEEP, ASLEEP.equals(now) ? "true" : null);
        }
        updateState(ThinClientConstants.CH_STATE, new StringType(now));
        updateState(ThinClientConstants.CH_CONNECTED, OnOffType.from("connected".equals(now)));
        if (before.equals(now) && whyBefore.equals(why)) {
            return;
        }
        service.changed();
        if (!before.equals(now)) {
            String event = switch (now) {
                case "starting" -> "STARTING";
                case "connected" -> "CONNECTED";
                case "off" -> "OFF";
                case "asleep" -> "ASLEEP";
                default -> "connected".equals(before) ? "DISCONNECTED" : "asleep".equals(before) ? "AWAKE"
                        : "starting".equals(before) || "off".equals(before) ? "STARTED" : null;
            };
            if (event != null) {
                fire(event, "login-failed".equals(why) ? "" : why); // that gets its own line below
            }
        }
        if ("login-failed".equals(why)) {
            fire("LOGIN_FAILED", "");
        }
    }

    private void fire(String event, String why) {
        logger.debug("{}: {} {}", getThing().getLabel(), event, why);
        triggerChannel(ThinClientConstants.CH_EVENT, event);
        service.event(getThing().getUID().getId(), getThing().getLabel(), event, why);
    }

    private void setProperty(String name, String value) {
        if (value != null && !value.isBlank() && !value.equals(getThing().getProperties().get(name))) {
            updateProperty(name, value);
        }
    }

    // ------------------------------------------------------------------ what openHAB asks

    @Override
    public void handleCommand(ChannelUID channel, Command command) {
        if (command instanceof RefreshType) {
            return;
        }
        String id = channel.getId();
        scheduler.execute(() -> {
            try {
                if (ThinClientConstants.CH_POWER.equals(id)) {
                    act(command == OnOffType.ON ? "wake" : "shutdown", "");
                } else if (ThinClientConstants.CH_COMMAND.equals(id)) {
                    act(command.toString().toLowerCase(Locale.ROOT), "");
                } else if (ThinClientConstants.CH_MESSAGE.equals(id)) {
                    act("message", command.toString());
                }
            } catch (IOException | IllegalArgumentException e) {
                logger.warn("{}: {} did not work: {}", getThing().getLabel(), command, e.getMessage());
            }
        });
    }

    /** wake, reboot, shutdown, reconnect, disconnect or message. */
    public void act(String what, String text) throws IOException {
        switch (what) {
            case "wake" -> sendWake();
            case "reboot", "shutdown", "reconnect", "disconnect", "numbers" -> tool(what);
            case "sleeptest" -> {
                tool(what);
                // the PC sleeps now; its own clock wakes it after 150 s when none of these does
                for (int after : new int[] { 45, 60, 75 }) {
                    scheduler.schedule(() -> {
                        try {
                            sendWake();
                        } catch (IOException e) {
                            logger.warn("{}: no wake signal for the sleep test: {}", getThing().getLabel(), e.getMessage());
                        }
                    }, after, TimeUnit.SECONDS);
                }
            }
            case "bluetooth" -> {
                if (!BLUETOOTH.matcher(text).matches()) {
                    throw new IllegalArgumentException("not a Bluetooth request");
                }
                tool("bluetooth " + text);
                if (!text.startsWith("pair") && !text.startsWith("forget")) {
                    return; // searching and connecting is nothing for the history
                }
                what = "bt-" + text.split(" ")[0];
            }
            case "message" -> tool("message " + HexFormat.of().formatHex(text.getBytes(StandardCharsets.UTF_8)));
            default -> throw new IllegalArgumentException("unknown action '" + what + "'");
        }
        service.event(getThing().getUID().getId(), getThing().getLabel(), "ACTION", what);
    }

    private void sendWake() throws IOException {
        ServerHandler s = service.server();
        String m = mac;
        if (s == null || m == null) {
            throw new IOException("the boot server is not running");
        }
        ProxyDhcpServer.wake(s.officeAddress(), m);
    }

    private void tool(String arguments) throws IOException {
        SshService.Result r = run("nn-thin " + arguments, Duration.ofSeconds(15));
        if (r.exit() != 0) {
            throw new IOException(r.output().isBlank() ? "error " + r.exit() : r.output().trim());
        }
    }

    public SshService.Result run(String command, Duration limit) throws IOException {
        return service.ssh().run(ip, hostKey, command, limit);
    }

    // ------------------------------------------------------------------ for the PC and the web page

    /** Everything the PC needs, only for a PC with a valid start token. */
    JsonObject settings() {
        ClientConfig c = config;
        JsonObject o = GSON.toJsonTree(c).getAsJsonObject();
        o.remove("mac");
        if (!c.autoLogin) {
            o.remove("password");
        }
        o.addProperty("name", hostName());
        o.addProperty("label", getThing().getLabel());
        o.addProperty("sshKey", service.ssh().publicKey());
        o.add("windows", GSON.toJsonTree(windowsPcs()));
        o.addProperty("hash", settingsHash());
        o.addProperty("now", System.currentTimeMillis()); // the PC sets its clock by it
        return o;
    }

    /** The Windows PCs someone may choose here instead of this PC's own one. */
    private List<WindowsPc> windowsPcs() {
        ServerHandler s = service.server();
        List<WindowsPc> all = s == null || !config.chooseWindows ? null : WindowsPc.all(s.settings().windowsPcs);
        return all == null ? List.of() : all;
    }

    private String settingsHash() {
        try {
            String all = GSON.toJson(config) + getThing().getLabel() + GSON.toJson(windowsPcs());
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(all.getBytes(StandardCharsets.UTF_8)), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String hostName() {
        String n = asciiName().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        n = n.length() > 40 ? n.substring(0, 40) : n;
        return n.isEmpty() ? "thinclient" : n;
    }

    String asciiName() {
        String l = getThing().getLabel();
        return Normalizer.normalize(l == null ? getThing().getUID().getId() : l, Normalizer.Form.NFD)
                .replaceAll("[^A-Za-z0-9 ._-]", "");
    }

    public Map<String, Object> view() {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", getThing().getUID().getId());
        v.put("label", getThing().getLabel());
        v.put("state", state);
        v.put("detail", detail);
        v.put("ip", ip);
        v.put("lastSeen", last.equals(Instant.EPOCH) ? null : last.toString());
        v.put("status", getThing().getStatus().toString());
        v.put("statusDetail", getThing().getStatusInfo().getStatusDetail().toString());
        v.put("report", report);
        JsonObject c = GSON.toJsonTree(getConfigAs(ClientConfig.class)).getAsJsonObject();
        String p = text(c, "password");
        c.remove("password");
        c.addProperty("passwordSaved", !p.isEmpty());
        v.put("config", c);
        return v;
    }

    boolean isRunning() {
        return !"off".equals(state) && !"asleep".equals(state);
    }

    boolean isConnected() {
        return "connected".equals(state);
    }

    String address() {
        return ip;
    }

    String hostKey() {
        return hostKey;
    }

    private static String text(JsonObject o, String name) {
        JsonElement e = o.get(name);
        String s = e != null && e.isJsonPrimitive() ? e.getAsString() : "";
        return s.length() > 300 ? s.substring(0, 300) : s;
    }

    private static double number(JsonObject o, String name) {
        try {
            JsonElement e = o.get(name);
            return e != null && e.isJsonPrimitive() ? e.getAsDouble() : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
