package be.geertroekeloos.openhab.thinclient.internal;

import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.binding.BaseThingHandlerFactory;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.ThingHandlerFactory;
import org.openhab.core.ui.components.UIComponentRegistryFactory;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

@Component(configurationPid = "binding.thinclient", service = ThingHandlerFactory.class)
public class ThinClientHandlerFactory extends BaseThingHandlerFactory {
    private final ThinClientService service;
    private final UIComponentRegistryFactory ui;

    @Activate
    public ThinClientHandlerFactory(@Reference ThinClientService service, @Reference UIComponentRegistryFactory ui) {
        this.service = service;
        this.ui = ui;
    }

    @Override
    public boolean supportsThingType(ThingTypeUID type) {
        return ThinClientConstants.TYPES.contains(type);
    }

    @Override
    protected ThingHandler createHandler(Thing thing) {
        if (ThinClientConstants.SERVER.equals(thing.getThingTypeUID()) && thing instanceof Bridge bridge) {
            return new ServerHandler(bridge, service, ui);
        }
        return ThinClientConstants.CLIENT.equals(thing.getThingTypeUID()) ? new ClientHandler(thing, service) : null;
    }
}
