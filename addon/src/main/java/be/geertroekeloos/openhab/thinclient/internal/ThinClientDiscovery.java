package be.geertroekeloos.openhab.thinclient.internal;

import java.util.Set;

import org.openhab.core.config.discovery.AbstractDiscoveryService;
import org.openhab.core.config.discovery.DiscoveryResultBuilder;
import org.openhab.core.config.discovery.DiscoveryService;
import org.openhab.core.thing.ThingUID;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;

/** A PC that asks to start from the network and is not registered appears in openHAB's inbox. */
@Component(service = DiscoveryService.class, immediate = true, configurationPid = "discovery.thinclient")
public class ThinClientDiscovery extends AbstractDiscoveryService implements ThinClientService.UnknownListener {
    private final ThinClientService service;

    @Activate
    public ThinClientDiscovery(@Reference ThinClientService service) {
        super(Set.of(ThinClientConstants.CLIENT), 5, true);
        this.service = service;
        service.addListener(this);
    }

    @Override
    @Deactivate
    protected void deactivate() {
        service.removeListener(this);
        super.deactivate();
    }

    @Override
    protected void startScan() {
        service.unknown().forEach(this::unknownPc);
    }

    @Override
    public void unknownPc(ThinClientService.UnknownPc pc) {
        ServerHandler s = service.server();
        if (s == null) {
            return;
        }
        thingDiscovered(DiscoveryResultBuilder.create(uid(pc.mac(), s)).withBridge(s.getThing().getUID())
                .withProperty("mac", pc.mac()).withRepresentationProperty("mac")
                .withLabel("Thin client " + (pc.model().isBlank() ? pc.mac() : pc.model() + " (" + pc.mac() + ")"))
                .build());
    }

    @Override
    public void nowKnown(String mac) {
        ServerHandler s = service.server();
        if (s != null) {
            thingRemoved(uid(mac, s));
        }
    }

    private static ThingUID uid(String mac, ServerHandler s) {
        return new ThingUID(ThinClientConstants.CLIENT, s.getThing().getUID(), mac.replace(":", ""));
    }
}
