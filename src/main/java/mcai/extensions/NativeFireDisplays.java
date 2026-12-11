package mcai.extensions;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Keeps the same vanilla fire models alive across frames so the client animates them. */
final class NativeFireDisplays {
    record Cell(int x, int y, int z) {}
    private record Visible(BlockDisplay display, Set<Player> viewers) {}

    private final Plugin plugin;
    private final World world;
    private final BlockData fire = Material.FIRE.createBlockData();
    private final Map<Cell, Visible> active = new HashMap<>();

    NativeFireDisplays(Plugin plugin, World world) {
        this.plugin = plugin;
        this.world = world;
    }

    void render(Map<Cell, Set<Player>> desired) {
        // Recheck occupancy: the cave sampler may still have air cached after a block is placed.
        desired.keySet().removeIf(cell -> !world.isChunkLoaded(cell.x() >> 4, cell.z() >> 4)
            || !world.getBlockAt(cell.x(), cell.y(), cell.z()).getType().isAir());
        active.entrySet().removeIf(entry -> {
            var display = entry.getValue().display();
            if (desired.containsKey(entry.getKey()) && display.isValid()) return false;
            display.remove();
            return true;
        });
        desired.forEach((cell, viewers) -> {
            var previous = active.get(cell);
            var display = previous == null ? spawn(cell) : previous.display();
            if (previous != null) {
                for (Player viewer : previous.viewers()) {
                    if (viewer.isOnline() && !viewers.contains(viewer)) viewer.hideEntity(plugin, display);
                }
            }
            for (Player viewer : viewers) {
                if (!viewer.canSee(display)) viewer.showEntity(plugin, display);
            }
            active.put(cell, new Visible(display, viewers));
        });
    }

    private BlockDisplay spawn(Cell cell) {
        return world.spawn(new Location(world, cell.x(), cell.y(), cell.z()), BlockDisplay.class, display -> {
            display.setVisibleByDefault(false);
            display.setPersistent(false);
            display.setGravity(false);
            display.setBlock(fire);
            display.setBrightness(new Display.Brightness(15, 15));
        });
    }

    void clear() {
        for (Visible visual : active.values()) visual.display().remove();
        active.clear();
    }
}
