package mcai.extensions;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Main-thread, terrain-preserving hazard for a single live round. */
final class FireRing {
    private static final double DAMAGE = 2.0;

    private final Server server;
    private final World world;
    private final FireRingVisuals visuals;
    private final FireRingRules rules;
    private final Set<UUID> alive;
    private final Runnable timeout;
    private final DamageSource damage = DamageSource.builder(DamageType.OUTSIDE_BORDER).build();
    private final long startedAt = System.nanoTime();
    private final BukkitTask task;
    private long lastDamageSecond;

    FireRing(JavaPlugin plugin, World world, Set<UUID> alive, FireRingRules rules, Predicate<UUID> isBedrock, Runnable timeout) {
        server = plugin.getServer();
        this.world = world;
        this.alive = alive;
        this.rules = rules;
        this.timeout = timeout;
        visuals = new FireRingVisuals(plugin, world, isBedrock);
        visuals.render(rules.radius());
        task = server.getScheduler().runTaskTimer(plugin, this::update, 5L, 5L);
    }

    void stop() {
        task.cancel();
        visuals.stop();
    }

    static boolean outside(double x, double z, int radius) {
        return x * x + z * z > radius * radius;
    }

    private void update() {
        long elapsed = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startedAt);
        if (elapsed >= rules.durationSeconds()) {
            timeout.run(); // Resolve the round before another damage pulse.
            return;
        }
        int radius = rules.radiusAt(elapsed);
        if (elapsed > lastDamageSecond) {
            lastDamageSecond = elapsed; // Do not pile up missed hits after a server stall.
            for (UUID id : List.copyOf(alive)) {
                Player player = server.getPlayer(id);
                if (player == null || player.isDead() || player.getWorld() != world) continue;
                GameMode mode = player.getGameMode();
                if (mode != GameMode.SURVIVAL && mode != GameMode.ADVENTURE) continue;
                Location at = player.getLocation();
                if (outside(at.getX(), at.getZ(), radius)) player.damage(DAMAGE, damage);
            }
        }
        visuals.render(radius);
    }
}
