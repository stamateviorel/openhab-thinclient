package be.geertroekeloos.openhab.thinclient.internal;

import java.io.IOException;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.openhab.core.library.types.DecimalType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.binding.BaseBridgeHandler;
import org.openhab.core.types.Command;
import org.openhab.core.ui.components.RootUIComponent;
import org.openhab.core.ui.components.UIComponent;
import org.openhab.core.ui.components.UIComponentRegistry;
import org.openhab.core.ui.components.UIComponentRegistryFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import be.geertroekeloos.openhab.thinclient.internal.pxe.ProxyDhcpServer;
import be.geertroekeloos.openhab.thinclient.internal.pxe.TftpServer;

/** The boot server itself: while this Thing is online, starting PCs get their answer from openHAB. */
public class ServerHandler extends BaseBridgeHandler {
    private static final String PAGE = "thinclients";

    private final Logger logger = LoggerFactory.getLogger(ServerHandler.class);
    private final ThinClientService service;
    private final UIComponentRegistryFactory ui;
    private volatile ServerConfig config = new ServerConfig();
    private ProxyDhcpServer dhcp;
    private TftpServer tftp;
    private Future<?> watch;

    public ServerHandler(Bridge bridge, ThinClientService service, UIComponentRegistryFactory ui) {
        super(bridge);
        this.service = service;
        this.ui = ui;
    }

    public ServerConfig settings() {
        return config;
    }

    public String bootUrl() {
        return "http://" + config.officeAddress + ":" + config.httpPort + ThinClientConstants.BOOT_PATH;
    }

    public Inet4Address officeAddress() throws IOException {
        return ThinClientService.ipv4(config.officeAddress);
    }

    @Override
    public void initialize() {
        config = getConfigAs(ServerConfig.class);
        service.setServer(this);
        updateStatus(ThingStatus.UNKNOWN);
        // also the retry: the network card may come up after openHAB at a restart of the machine
        watch = scheduler.scheduleWithFixedDelay(this::ensureRunning, 0, 30, TimeUnit.SECONDS);
        scheduler.schedule(this::removePage, 5, TimeUnit.SECONDS);
    }

    private synchronized void ensureRunning() {
        try {
            Inet4Address address = officeAddress();
            if (NetworkInterface.getByInetAddress(address) == null) {
                stop();
                updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                        "@text/offline.no-address [\"" + config.officeAddress + "\"]");
                return;
            }
            if (dhcp == null) {
                tftp = new TftpServer(address, config.tftpPort, service::tftp);
                dhcp = new ProxyDhcpServer(address, bootUrl(), service::mayAnswer,
                        new ProxyDhcpServer.Ports(config.dhcpPort, config.dhcpClientPort, config.pxePort));
                logger.info("Thin client boot server answers on {}", address.getHostAddress());
            }
            if (service.imageReady()) {
                updateStatus(ThingStatus.ONLINE);
            } else {
                updateStatus(ThingStatus.ONLINE, ThingStatusDetail.NONE, "@text/online.no-image");
            }
            updateProperty("image", service.imageVersion());
        } catch (BindException e) {
            stop();
            String why = e.getMessage() != null && e.getMessage().contains("ermission") ? "@text/offline.no-permission"
                    : "@text/offline.port-in-use";
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, why);
        } catch (IOException | RuntimeException e) {
            stop();
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR, e.getMessage());
        }
    }

    private synchronized void stop() {
        if (dhcp != null) {
            dhcp.close();
            dhcp = null;
        }
        if (tftp != null) {
            tftp.close();
            tftp = null;
        }
    }

    @Override
    public void dispose() {
        Future<?> w = watch;
        if (w != null) {
            w.cancel(true);
        }
        stop();
        service.clearServer(this);
    }

    @Override
    public void handleCommand(ChannelUID channel, Command command) {
        service.changed();
    }

    void updateCounts(Collection<ClientHandler> clients) {
        updateState(ThinClientConstants.CH_ONLINE_COUNT,
                new DecimalType(clients.stream().filter(ClientHandler::isRunning).count()));
        updateState(ThinClientConstants.CH_CONNECTED_COUNT,
                new DecimalType(clients.stream().filter(ClientHandler::isConnected).count()));
    }

    void newPc(String mac) {
        triggerChannel(ThinClientConstants.CH_EVENT, "NEW_PC");
    }

    /** IPv4 addresses of this machine, for the choice in the web page. */
    public static List<String> addresses() {
        try {
            return Collections.list(NetworkInterface.getNetworkInterfaces()).stream()
                    .flatMap(n -> n.inetAddresses().filter(a -> a instanceof Inet4Address && !a.isLoopbackAddress())
                            .map(a -> a.getHostAddress() + " " + n.getName()))
                    .sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** The first version put a page around ours in openHAB's menu. That one goes; a page with anything else in it stays. */
    private void removePage() {
        try {
            UIComponentRegistry pages = ui.getRegistry("ui:page");
            RootUIComponent page = pages.get(PAGE);
            if (page != null && onlyOurFrame(page)) {
                pages.remove(PAGE);
            }
        } catch (RuntimeException e) {
            logger.debug("The old menu page could not be removed: {}", e.toString());
        }
    }

    /** One line of components, down to our frame: exactly what this add-on made. */
    static boolean onlyOurFrame(UIComponent c) {
        List<UIComponent> inside = c.getSlots() == null ? List.of()
                : c.getSlots().values().stream().flatMap(List::stream).toList();
        return inside.isEmpty()
                ? "oh-webframe-card".equals(c.getType())
                        && (ThinClientConstants.WEB_PATH + "/index.html").equals(c.getConfig().get("src"))
                : inside.size() == 1 && onlyOurFrame(inside.get(0));
    }
}
