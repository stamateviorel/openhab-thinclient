package be.geertroekeloos.openhab.thinclient.actions;

import java.io.IOException;
import java.time.Duration;

import org.openhab.core.automation.annotation.ActionInput;
import org.openhab.core.automation.annotation.ActionOutput;
import org.openhab.core.automation.annotation.RuleAction;
import org.openhab.core.thing.binding.ThingActions;
import org.openhab.core.thing.binding.ThingActionsScope;
import org.openhab.core.thing.binding.ThingHandler;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ServiceScope;
import org.slf4j.LoggerFactory;

import be.geertroekeloos.openhab.thinclient.internal.ClientHandler;
import be.geertroekeloos.openhab.thinclient.internal.SshService;

/** What a rule can do with a thin client. */
@Component(scope = ServiceScope.PROTOTYPE, service = ThinClientActions.class)
@ThingActionsScope(name = "thinclient")
public class ThinClientActions implements ThingActions {
    private ClientHandler handler;

    @Override
    public void setThingHandler(ThingHandler handler) {
        this.handler = handler instanceof ClientHandler c ? c : null;
    }

    @Override
    public ThingHandler getThingHandler() {
        return handler;
    }

    @RuleAction(label = "@text/action.wake.label", description = "@text/action.wake.description")
    public @ActionOutput(name = "result", type = "java.lang.Boolean") Boolean wake() {
        return act("wake", "");
    }

    @RuleAction(label = "@text/action.reboot.label", description = "@text/action.reboot.description")
    public @ActionOutput(name = "result", type = "java.lang.Boolean") Boolean reboot() {
        return act("reboot", "");
    }

    @RuleAction(label = "@text/action.shutdown.label", description = "@text/action.shutdown.description")
    public @ActionOutput(name = "result", type = "java.lang.Boolean") Boolean shutdown() {
        return act("shutdown", "");
    }

    @RuleAction(label = "@text/action.reconnect.label", description = "@text/action.reconnect.description")
    public @ActionOutput(name = "result", type = "java.lang.Boolean") Boolean reconnect() {
        return act("reconnect", "");
    }

    @RuleAction(label = "@text/action.message.label", description = "@text/action.message.description")
    public @ActionOutput(name = "result", type = "java.lang.Boolean") Boolean showMessage(
            @ActionInput(name = "text", label = "@text/action.message.text") String text) {
        return act("message", text == null ? "" : text);
    }

    @RuleAction(label = "@text/action.run.label", description = "@text/action.run.description")
    public @ActionOutput(name = "result", type = "java.lang.String") String runCommand(
            @ActionInput(name = "command", label = "@text/action.run.command") String command) {
        ClientHandler h = handler;
        if (h == null || command == null || command.isBlank()) {
            return "";
        }
        try {
            SshService.Result r = h.run(command, Duration.ofSeconds(30));
            return r.output();
        } catch (IOException e) {
            LoggerFactory.getLogger(ThinClientActions.class).warn("Command on {} did not work: {}",
                    h.getThing().getLabel(), e.getMessage());
            return "";
        }
    }

    private Boolean act(String what, String text) {
        ClientHandler h = handler;
        if (h == null) {
            return false;
        }
        try {
            h.act(what, text);
            return true;
        } catch (IOException e) {
            LoggerFactory.getLogger(ThinClientActions.class).warn("{} on {} did not work: {}", what,
                    h.getThing().getLabel(), e.getMessage());
            return false;
        }
    }

    public static Boolean wake(ThingActions actions) {
        return ((ThinClientActions) actions).wake();
    }

    public static Boolean reboot(ThingActions actions) {
        return ((ThinClientActions) actions).reboot();
    }

    public static Boolean shutdown(ThingActions actions) {
        return ((ThinClientActions) actions).shutdown();
    }

    public static Boolean reconnect(ThingActions actions) {
        return ((ThinClientActions) actions).reconnect();
    }

    public static Boolean showMessage(ThingActions actions, String text) {
        return ((ThinClientActions) actions).showMessage(text);
    }

    public static String runCommand(ThingActions actions, String command) {
        return ((ThinClientActions) actions).runCommand(command);
    }
}
