package mcai.extensions;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.geysermc.cumulus.form.SimpleForm;
import org.geysermc.cumulus.form.impl.FormDefinitions;
import org.geysermc.floodgate.api.FloodgateApi;

// Use Floodgate's own Cumulus response decoder; only the network transport is replaced.
public final class BedrockFormsTest {
    static void reply(SimpleForm form, String data) throws Exception {
        FormDefinitions.instance().definitionFor(form).handleFormResponse(form, data);
    }

    public static void main(String[] args) throws Exception {
        var id = UUID.randomUUID();
        var sent = new ArrayList<SimpleForm>();
        var main = new ArrayDeque<Runnable>();
        var actions = new AtomicInteger();
        var api = (FloodgateApi) Proxy.newProxyInstance(FloodgateApi.class.getClassLoader(),
            new Class<?>[] {FloodgateApi.class}, (proxy, method, params) -> switch (method.getName()) {
                case "isFloodgatePlayer" -> id.equals(params[0]);
                case "sendForm" -> { assert id.equals(params[0]); yield sent.add((SimpleForm) params[1]); }
                default -> throw new AssertionError(method);
            });
        var menu = new BedrockForms(api, main::add);
        assert menu.isBedrock(id) && !menu.isBedrock(UUID.randomUUID());
        menu.show(id, false, false, actions::incrementAndGet);
        menu.show(id, false, false, actions::incrementAndGet);
        assert sent.size() == 1 : "lobby refresh reopened the form";
        var ready = sent.getFirst();
        assert ready.title().equals("Hunger Game");
        assert ready.buttons().getFirst().text().equals("Ready");
        reply(ready, "9"); // malformed selection is ignored by the bridge
        while (!main.isEmpty()) main.remove().run();
        assert actions.get() == 0;
        menu.show(id, false, true, actions::incrementAndGet);
        for (String dismissal : new String[] { "1", "null" }) {
            reply(sent.getLast(), dismissal); // Close button or dismiss/back
            reply(sent.getLast(), "0"); // even a delayed tap cannot use a dismissed form
            while (!main.isEmpty()) main.remove().run();
            assert actions.get() == 0 : "unexpected action after " + dismissal;
            menu.show(id, false, true, actions::incrementAndGet);
        }
        reply(sent.getLast(), "0"); reply(sent.getLast(), "0");
        assert actions.get() == 0 : "response mutated game state before the server tick";
        while (!main.isEmpty()) main.remove().run();
        assert actions.get() == 1 : "tap must count once";
        menu.show(id, true, true, actions::decrementAndGet);
        var unready = sent.getLast();
        assert unready.buttons().getFirst().text().equals("Unready");
        reply(unready, "0"); main.remove().run();
        assert actions.get() == 0;
        // A reply in flight when the round changes, the command is used, the menu is
        // replaced, or the player reconnects must not change the next readiness state.
        for (Runnable invalidate : new Runnable[] { menu::clear, () -> menu.forget(id), () -> menu.invalidate(id),
                () -> menu.show(id, false, true, actions::incrementAndGet) }) {
            menu.show(id, false, true, actions::incrementAndGet);
            reply(sent.getLast(), "0"); invalidate.run(); main.remove().run();
            assert actions.get() == 0;
        }
        System.out.println("PASS: native Ready/Unready, dismiss/invalid, main-thread dispatch, duplicate and stale responses");
    }
}
