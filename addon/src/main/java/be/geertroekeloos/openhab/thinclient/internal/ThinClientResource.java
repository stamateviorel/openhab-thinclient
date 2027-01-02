package be.geertroekeloos.openhab.thinclient.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.openhab.core.common.registry.Registry;
import org.openhab.core.auth.Role;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.core.validation.ConfigValidationException;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.CoreItemFactory;
import org.openhab.core.items.ItemFactory;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.ManagedThingProvider;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingRegistry;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.link.ItemChannelLink;
import org.openhab.core.thing.link.ItemChannelLinkRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.service.jakartars.whiteboard.propertytypes.JSONRequired;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

/** /rest/thinclient: everything the management page does. openHAB itself checks the administrator login. */
@Component(service = { RESTResource.class, ThinClientResource.class })
@JakartarsResource
@JakartarsName("thinclient")
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path("thinclient")
@RolesAllowed({ Role.ADMIN })
@Produces(MediaType.APPLICATION_JSON)
public class ThinClientResource implements RESTResource {
    private static final ThingUID SERVER_UID = new ThingUID(ThinClientConstants.SERVER, "server");
    private static final String AUTO_TAG = "ThinClientItem";
    /** The only settings the page may write; the names are the fields of ClientConfig / ServerConfig. */
    private static final Set<String> CLIENT_KEYS = Set.of("mac", "rdpHost", "rdpPort", "domain", "user", "password",
            "autoLogin", "screens", "resolution", "layout", "keyboard", "language", "sound", "microphone", "camera", "usbDrives",
            "cardReader", "clipboard", "screenOffMinutes", "extraOptions", "chooseWindows", "loginAfterScreenOff",
            "sleepMinutes");
    private static final Set<String> SERVER_KEYS = Set.of("officeAddress", "answerUnknown", "unknownWait",
            "leaveAlone", "windowsPcs");
    private static final Set<String> ACTIONS = Set.of("wake", "reboot", "shutdown", "reconnect", "disconnect",
            "message", "numbers", "sleeptest", "bluetooth");

    private final Logger logger = LoggerFactory.getLogger(ThinClientResource.class);
    private final Gson gson = new Gson();
    private final ThinClientService service;
    private final ThingRegistry things;
    private final ManagedThingProvider managed;
    private final ItemRegistry items;
    // a class in openHAB 5.3, an interface in 5.4: called as what both are, so one add-on fits both
    private final Registry<ItemChannelLink, String> links;
    private final ItemFactory factory;

    @Activate
    public ThinClientResource(@Reference ThinClientService service, @Reference ThingRegistry things,
            @Reference ManagedThingProvider managed, @Reference ItemRegistry items,
            @Reference(service = ItemChannelLinkRegistry.class) Registry<ItemChannelLink, String> links,
            @Reference(target = "(component.name=org.openhab.core.library.CoreItemFactory)") ItemFactory factory) {
        this.service = service;
        this.things = things;
        this.managed = managed;
        this.items = items;
        this.links = links;
        this.factory = factory;
    }

    @GET
    public Response overview() {
        Map<String, Object> all = new LinkedHashMap<>();
        Thing server = server();
        if (server == null && startList()) {
            server = server();
        }
        Set<String> alone = Set.of();
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("exists", server != null);
        s.put("addresses", ServerHandler.addresses());
        s.put("image", service.imageVersion());
        if (server != null) {
            s.put("status", server.getStatus().toString());
            s.put("statusDetail", server.getStatusInfo().getStatusDetail().toString());
            s.put("problem", problem(server));
            ServerHandler h = service.server();
            if (h != null) {
                JsonObject c = gson.toJsonTree(h.settings()).getAsJsonObject();
                c.keySet().retainAll(SERVER_KEYS);
                s.put("config", c);
                alone = ThinClientService.leftAlone(h.settings());
            }
        }
        all.put("server", s);
        List<Map<String, Object>> clients = new ArrayList<>();
        for (Thing t : things.getAll()) {
            if (ThinClientConstants.CLIENT.equals(t.getThingTypeUID())) {
                if (t.getHandler() instanceof ClientHandler h) {
                    Map<String, Object> v = h.view();
                    v.put("editable", managed.get(t.getUID()) != null);
                    v.put("problem", problem(t));
                    v.put("leftAlone", alone.contains(ThinClientConstants.mac(String.valueOf(t.getConfiguration().get("mac")))));
                    clients.add(v);
                }
            }
        }
        clients.sort((a, b) -> String.valueOf(a.get("label")).compareToIgnoreCase(String.valueOf(b.get("label"))));
        all.put("clients", clients);
        all.put("unknown", service.unknown().stream().map(u -> Map.of("mac", u.mac(), "model", u.model(), "serial",
                u.serial(), "ip", u.ip(), "last", u.last().toString())).toList());
        all.put("events", service.events().stream().limit(100).map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", e.at().toString());
            m.put("client", e.client());
            m.put("label", e.label());
            m.put("event", e.event());
            m.put("detail", e.detail());
            return m;
        }).toList());
        return ok(all);
    }

    /**
     * The list the installer left: the server's settings and the PCs that already exist, used once, while there is no
     * server yet.
     *
     * @return whether the server was made
     */
    private synchronized boolean startList() {
        java.nio.file.Path file = service.startList();
        if (server() != null || !Files.isRegularFile(file)) {
            return false;
        }
        try {
            JsonObject list = parse(Files.readString(file));
            JsonObject first = list == null ? null : list.getAsJsonObject("server");
            Map<String, Object> settings = values(first, SERVER_KEYS);
            Thing server = settings == null ? null
                    : things.createThingOfType(ThinClientConstants.SERVER, SERVER_UID, null, "Thin client server",
                            new Configuration(settings));
            if (server == null) {
                logger.warn("The start list {} could not be used", file);
                return false;
            }
            things.add(server);
            for (JsonElement e : list.getAsJsonArray("clients")) {
                JsonObject o = e.getAsJsonObject();
                Map<String, Object> v = values(o, CLIENT_KEYS);
                String label = label(o), mac = v == null ? null : ThinClientConstants.mac(String.valueOf(v.get("mac")));
                Thing t = mac == null || label == null ? null
                        : things.createThingOfType(ThinClientConstants.CLIENT,
                                new ThingUID(ThinClientConstants.CLIENT, SERVER_UID, mac.replace(":", "")), SERVER_UID,
                                label, new Configuration(v));
                if (t == null) {
                    logger.warn("A PC in the start list could not be added: {}", label);
                    continue;
                }
                things.add(t);
                createItems(t, label);
            }
            Files.move(file, file.resolveSibling("start.done.json"), StandardCopyOption.REPLACE_EXISTING);
            logger.info("Thin client server set up from the start list");
            return true;
        } catch (IOException | RuntimeException e) {
            logger.warn("The start list {} could not be used: {}", file, e.getMessage());
            return server() != null;
        }
    }

    /** "@text/offline.no-permission" becomes "offline.no-permission": the page has its own words for them. */
    private static String problem(Thing t) {
        String d = t.getStatusInfo().getDescription();
        return d == null ? "" : d.startsWith("@text/") ? d.substring(6) : d;
    }

    @PUT
    @Path("server")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response saveServer(String body, @Context SecurityContext who) {
        JsonObject o = parse(body);
        Map<String, Object> values = values(o, SERVER_KEYS);
        if (values == null) {
            return bad("bad-input");
        }
        if (WindowsPc.all(String.valueOf(values.getOrDefault("windowsPcs", ""))) == null) {
            return bad("bad-windows");
        }
        try {
            if (values.containsKey("officeAddress")) {
                ThinClientService.ipv4(String.valueOf(values.get("officeAddress")));
            }
        } catch (IOException e) {
            return bad("bad-address");
        }
        Thing server = server();
        if (server == null) {
            Thing t = things.createThingOfType(ThinClientConstants.SERVER, SERVER_UID, null, "Thin client server",
                    new Configuration(values));
            if (t == null) {
                return bad("not-created");
            }
            things.add(t);
        } else {
            if (managed.get(server.getUID()) == null) {
                return bad("in-file");
            }
            if (!configure(server, values)) {
                return bad("bad-input");
            }
        }
        logger.info("Thin client server settings saved by {}", name(who));
        return ok(Map.of("saved", true));
    }

    @POST
    @Path("clients")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response add(String body, @Context SecurityContext who) {
        JsonObject o = parse(body);
        Map<String, Object> values = values(o, CLIENT_KEYS);
        String label = label(o);
        String mac = values == null ? null : ThinClientConstants.mac(String.valueOf(values.get("mac")));
        Thing server = server();
        if (values == null || label == null) {
            return bad("bad-input");
        }
        if (mac == null) {
            return bad("bad-mac");
        }
        if (server == null) {
            return bad("no-server");
        }
        if (String.valueOf(values.getOrDefault("rdpHost", "")).isBlank()) {
            return bad("bad-input");
        }
        for (Thing t : things.getAll()) {
            if (ThinClientConstants.CLIENT.equals(t.getThingTypeUID())
                    && mac.equals(ThinClientConstants.mac(String.valueOf(t.getConfiguration().get("mac"))))) {
                return bad("same-mac");
            }
        }
        values.put("mac", mac);
        ThingUID uid = new ThingUID(ThinClientConstants.CLIENT, server.getUID(), mac.replace(":", ""));
        Thing t = things.createThingOfType(ThinClientConstants.CLIENT, uid, server.getUID(), label,
                new Configuration(values));
        if (t == null) {
            return bad("not-created");
        }
        things.add(t);
        if (o.has("createItems") && o.get("createItems").getAsBoolean()) {
            createItems(t, label);
        }
        logger.info("Thin client {} ({}) added by {}", label, mac, name(who));
        return ok(Map.of("id", uid.getId()));
    }

    @PUT
    @Path("clients/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response save(@PathParam("id") String id, String body, @Context SecurityContext who) {
        Thing t = client(id);
        if (t == null) {
            return notFound();
        }
        if (managed.get(t.getUID()) == null) {
            return bad("in-file");
        }
        JsonObject o = parse(body);
        Map<String, Object> values = values(o, CLIENT_KEYS);
        String label = label(o);
        if (values == null || label == null) {
            return bad("bad-input");
        }
        if (values.containsKey("mac")) {
            String mac = ThinClientConstants.mac(String.valueOf(values.get("mac")));
            if (mac == null) {
                return bad("bad-mac");
            }
            ClientHandler other = service.client(mac);
            if (other != null && !other.getThing().getUID().equals(t.getUID())) {
                return bad("same-mac");
            }
            values.put("mac", mac);
        }
        if (values.containsKey("layout")) {
            String layout = Layout.clean(String.valueOf(values.get("layout")));
            if (layout == null) {
                return bad("bad-input");
            }
            values.put("layout", layout);
        }
        if (!configure(t, values)) {
            return bad("bad-input");
        }
        if (!label.equals(t.getLabel())) {
            t.setLabel(label);
            things.update(t);
        }
        logger.info("Thin client {} saved by {}", label, name(who));
        return ok(Map.of("saved", true));
    }

    @DELETE
    @Path("clients/{id}")
    public Response delete(@PathParam("id") String id, @Context SecurityContext who) {
        Thing t = client(id);
        if (t == null) {
            return notFound();
        }
        if (managed.get(t.getUID()) == null) {
            return bad("in-file");
        }
        removeItems(t);
        things.remove(t.getUID());
        service.forgetPairings(ThinClientConstants.mac(String.valueOf(t.getConfiguration().get("mac"))));
        logger.info("Thin client {} deleted by {}", t.getLabel(), name(who));
        return ok(Map.of("deleted", true));
    }

    @POST
    @Path("clients/{id}/action")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response action(@PathParam("id") String id, String body, @Context SecurityContext who) {
        ClientHandler h = handler(id);
        JsonObject o = parse(body);
        if (h == null) {
            return notFound();
        }
        String what = o == null || !o.has("action") ? "" : o.get("action").getAsString();
        if (!ACTIONS.contains(what)) {
            return bad("bad-input");
        }
        try {
            h.act(what, o.has("text") ? o.get("text").getAsString() : "");
            logger.info("Thin client {}: {} by {}", h.getThing().getLabel(), what, name(who));
            return ok(Map.of("done", true));
        } catch (IllegalArgumentException e) {
            return bad("bad-input");
        } catch (IOException e) {
            return failed(e);
        }
    }

    /** From now on this PC starts from here: takes it off the leaveAlone list. */
    @POST
    @Path("clients/{id}/start-here")
    public Response startHere(@PathParam("id") String id, @Context SecurityContext who) {
        Thing t = client(id), server = server();
        ServerHandler h = service.server();
        if (t == null || server == null || h == null) {
            return notFound();
        }
        if (managed.get(server.getUID()) == null) {
            return bad("in-file");
        }
        String mac = ThinClientConstants.mac(String.valueOf(t.getConfiguration().get("mac")));
        String rest = ThinClientService.leftAlone(h.settings()).stream().filter(m -> !m.equals(mac)).sorted()
                .collect(Collectors.joining(", "));
        if (!configure(server, Map.of("leaveAlone", rest))) {
            return bad("bad-input");
        }
        logger.info("Thin client {} starts from openHAB from now on, says {}", t.getLabel(), name(who));
        return ok(Map.of("done", true));
    }

    @POST
    @Path("clients/{id}/command")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response command(@PathParam("id") String id, String body, @Context SecurityContext who) {
        ClientHandler h = handler(id);
        JsonObject o = parse(body);
        if (h == null) {
            return notFound();
        }
        String c = o == null || !o.has("command") ? "" : o.get("command").getAsString();
        if (c.isBlank()) {
            return bad("bad-input");
        }
        try {
            // the command itself is not logged: it may hold a password
            logger.info("Command on thin client {} by {}", h.getThing().getLabel(), name(who));
            SshService.Result r = h.run(c, Duration.ofSeconds(60));
            return ok(Map.of("exit", r.exit(), "output", r.output()));
        } catch (IOException e) {
            return failed(e);
        }
    }

    @DELETE
    @Path("unknown/{mac}")
    public Response forget(@PathParam("mac") String mac) {
        String m = ThinClientConstants.mac(mac);
        if (m != null) {
            service.forgetUnknown(m);
        }
        return ok(Map.of("done", true));
    }

    // ------------------------------------------------------------------ items for automations

    private record Point(String suffix, String type, String channel, String label, String icon, String... tags) {
    }

    private static final List<Point> POINTS = List.of(
            new Point("Power", CoreItemFactory.SWITCH, ThinClientConstants.CH_POWER, "aan/uit", "switch", "Switch",
                    "Power"),
            new Point("State", CoreItemFactory.STRING, ThinClientConstants.CH_STATE, "toestand", "screen", "Status"),
            new Point("Connected", CoreItemFactory.SWITCH, ThinClientConstants.CH_CONNECTED, "verbonden", "network",
                    "Status"),
            new Point("Message", CoreItemFactory.STRING, ThinClientConstants.CH_MESSAGE, "bericht", "text", "Control"));

    private void createItems(Thing t, String label) {
        // "Bureau Één" becomes ThinClient_Bureau_Een
        String base = "ThinClient_" + Normalizer.normalize(label, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .replaceAll("[^A-Za-z0-9]+", "_");
        if (items.get(base) != null) {
            base = base + "_" + t.getUID().getId();
        }
        try {
            GroupItem group = new GroupItem(base);
            group.setLabel(label);
            group.setCategory("screen");
            group.addTags("Equipment", AUTO_TAG);
            items.add(group);
            for (Point p : POINTS) {
                if (!(factory.createItem(p.type(), base + "_" + p.suffix()) instanceof GenericItem i)) {
                    continue;
                }
                i.setLabel(label + " " + p.label());
                i.setCategory(p.icon());
                i.addTags(p.tags());
                i.addTag(AUTO_TAG);
                i.addGroupName(base);
                items.add(i);
                links.add(new ItemChannelLink(i.getName(), new ChannelUID(t.getUID(), p.channel())));
            }
        } catch (RuntimeException e) {
            logger.warn("The items of thin client {} could not all be made: {}", label, e.getMessage());
        }
    }

    /** Only the items made by {@link #createItems}; an item someone made or linked himself stays. */
    private void removeItems(Thing t) {
        String group = null;
        for (ItemChannelLink l : links.getAll()) {
            if (l.getLinkedUID().getThingUID().equals(t.getUID())) {
                Item i = items.get(l.getItemName());
                if (i != null && i.hasTag(AUTO_TAG)) {
                    group = i.getGroupNames().stream().filter(g -> {
                        Item gi = items.get(g);
                        return gi != null && gi.hasTag(AUTO_TAG);
                    }).findFirst().orElse(group);
                    links.remove(l.getUID());
                    items.remove(i.getName());
                }
            }
        }
        if (group != null && items.get(group) instanceof GroupItem g && g.getMembers().isEmpty()) {
            items.remove(group);
        }
    }

    // ------------------------------------------------------------------ small helpers

    /** openHAB wants all required settings at once, so what is not in the change keeps its value. */
    private boolean configure(Thing t, Map<String, Object> change) {
        Map<String, Object> all = new HashMap<>(t.getConfiguration().getProperties());
        all.putAll(change);
        try {
            things.updateConfiguration(t.getUID(), all);
            return true;
        } catch (ConfigValidationException e) {
            logger.debug("Settings of {} refused: {}", t.getUID(), e.getValidationMessages());
            return false;
        }
    }

    private Thing server() {
        ServerHandler h = service.server();
        if (h != null) {
            return h.getThing();
        }
        return things.getAll().stream().filter(t -> ThinClientConstants.SERVER.equals(t.getThingTypeUID())).findFirst()
                .orElse(null);
    }

    private Thing client(String id) {
        return things.getAll().stream()
                .filter(t -> ThinClientConstants.CLIENT.equals(t.getThingTypeUID()) && t.getUID().getId().equals(id))
                .findFirst().orElse(null);
    }

    private ClientHandler handler(String id) {
        Thing t = client(id);
        return t != null && t.getHandler() instanceof ClientHandler h ? h : null;
    }

    private JsonObject parse(String body) {
        try {
            return gson.fromJson(body, JsonObject.class);
        } catch (JsonParseException e) {
            return null;
        }
    }

    private static String label(JsonObject o) {
        String l = o == null || !o.has("label") || !o.get("label").isJsonPrimitive() ? ""
                : o.get("label").getAsString().trim();
        return l.isEmpty() || l.length() > 60 ? null : l;
    }

    /** Known names with a plain value; null when the body is not that. */
    private static Map<String, Object> values(JsonObject o, Set<String> allowed) {
        if (o == null || !o.has("config") || !o.get("config").isJsonObject()) {
            return null;
        }
        Map<String, Object> out = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("config").entrySet()) {
            if (!allowed.contains(e.getKey()) || !(e.getValue() instanceof JsonPrimitive p)) {
                return null;
            }
            out.put(e.getKey(), p.isBoolean() ? (Object) p.getAsBoolean() : p.isNumber() ? p.getAsBigDecimal()
                    : p.getAsString().replaceAll("[\\r\\n\\x00]", "").trim());
        }
        return out;
    }

    private static String name(SecurityContext who) {
        return who.getUserPrincipal() == null ? "?" : who.getUserPrincipal().getName();
    }

    private Response ok(Object o) {
        return Response.ok(new com.google.gson.GsonBuilder().serializeNulls().create().toJson(o)).build();
    }

    private Response bad(String code) {
        return Response.status(400).entity(gson.toJson(Map.of("error", code))).build();
    }

    private Response notFound() {
        return Response.status(404).entity(gson.toJson(Map.of("error", "not-found"))).build();
    }

    private Response failed(IOException e) {
        return Response.status(502).entity(gson.toJson(Map.of("error", "no-answer", "text",
                String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT).contains("not running") ? "" : String.valueOf(e.getMessage())))).build();
    }
}
