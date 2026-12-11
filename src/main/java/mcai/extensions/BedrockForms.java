package mcai.extensions;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.geysermc.cumulus.form.SimpleForm;
import org.geysermc.floodgate.api.FloodgateApi;

// Kept separate so Java-only servers do not need Floodgate or Cumulus at runtime.
final class BedrockForms {
    private final FloodgateApi api;
    private final Consumer<Runnable> onMainThread;
    private final Map<UUID, Long> offered = new HashMap<>();
    private long serial;

    static BedrockForms connect(Consumer<Runnable> onMainThread) {
        return new BedrockForms(FloodgateApi.getInstance(), onMainThread);
    }

    BedrockForms(FloodgateApi api, Consumer<Runnable> onMainThread) {
        this.api = api;
        this.onMainThread = onMainThread;
    }

    boolean isBedrock(UUID id) { return api.isFloodgatePlayer(id); }

    // Auto-offer only once per lobby; an explicit /hungergame can replace a dismissed form.
    void show(UUID id, boolean ready, boolean explicit, Runnable select) {
        if (!explicit && offered.containsKey(id)) return;
        long ticket = ++serial;
        offered.put(id, ticket);
        Consumer<Boolean> finish = selected -> onMainThread.accept(() -> {
            // Consume only this ticket, even if a newer menu opened before this tick.
            if (offered.replace(id, ticket, 0L) && selected) select.run();
        });
        var form = SimpleForm.builder().title("Hunger Game")
            .content(ready ? "You are ready for the next round."
                : "Ready for the next round? When everyone is ready, your inventory is cleared and the countdown begins.")
            .button(ready ? "Unready" : "Ready").button("Close")
            .validResultHandler(response -> finish.accept(response.clickedButtonId() == 0))
            .closedOrInvalidResultHandler(() -> finish.accept(false)).build();
        if (!api.sendForm(id, form)) offered.remove(id, ticket);
    }

    void invalidate(UUID id) { offered.computeIfPresent(id, (key, ticket) -> 0L); }
    void forget(UUID id) { offered.remove(id); }
    void clear() { offered.clear(); }
}
