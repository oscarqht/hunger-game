package mcai.extensions;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

// The camera can still observe the game. Only its visibility to other clients changes.
final class CameraGuard implements Listener {
    private final JavaPlugin plugin;
    private final Predicate<World> scoped;
    private final String configured;
    private final Set<UUID> hidden = new HashSet<>();

    CameraGuard(JavaPlugin plugin, Predicate<World> scoped, String configured) {
        this.plugin = plugin;
        this.scoped = scoped;
        this.configured = configured;
    }

    boolean matches(Player p) {
        String name = p.getName();
        return name.equalsIgnoreCase("MCAI_Cam") || name.equalsIgnoreCase("MCAI_Camera") || name.equalsIgnoreCase(configured);
    }

    boolean protectedCamera(Player p) { return matches(p) && scoped.test(p.getWorld()); }

    void sync(Player player) {
        if (protectedCamera(player)) {
            hidden.add(player.getUniqueId());
            for (Player viewer : plugin.getServer().getOnlinePlayers()) {
                if (!viewer.equals(player)) viewer.hidePlayer(plugin, player);
            }
            if (player.getGameMode() != GameMode.SPECTATOR) player.setGameMode(GameMode.SPECTATOR);
        } else if (hidden.remove(player.getUniqueId())) {
            for (Player viewer : plugin.getServer().getOnlinePlayers()) {
                if (!viewer.equals(player)) viewer.showPlayer(plugin, player);
            }
        }
        // The viewer may have connected after the camera, including as a spectator.
        for (UUID id : hidden) {
            Player camera = plugin.getServer().getPlayer(id);
            if (camera != null && !camera.equals(player)) player.hidePlayer(plugin, camera);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST) public void join(PlayerJoinEvent event) {
        sync(event.getPlayer());
        if (protectedCamera(event.getPlayer())) event.joinMessage(null);
    }

    @EventHandler public void changedWorld(PlayerChangedWorldEvent event) { sync(event.getPlayer()); }

    @EventHandler public void respawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> { if (player.isOnline()) sync(player); });
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void mode(PlayerGameModeChangeEvent event) {
        if (protectedCamera(event.getPlayer()) && event.getNewGameMode() != GameMode.SPECTATOR) event.setCancelled(true);
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        if (hidden.remove(event.getPlayer().getUniqueId())) event.quitMessage(null);
    }

    @EventHandler(ignoreCancelled = true) public void death(PlayerDeathEvent event) {
        if (protectedCamera(event.getEntity())) event.deathMessage(null);
    }
}
