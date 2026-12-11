package mcai.extensions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockSupport;
import org.bukkit.block.data.Waterlogged;

final class RoundSpawns {
    private static final int RADIUS = 32;
    private static final int TARGET_DISTANCE_SQUARED = 8 * 8;
    private static final Set<Material> HAZARDS = EnumSet.of(Material.LAVA, Material.WATER, Material.BUBBLE_COLUMN,
        Material.FIRE, Material.SOUL_FIRE, Material.MAGMA_BLOCK, Material.CACTUS, Material.CAMPFIRE,
        Material.SOUL_CAMPFIRE, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE, Material.POWDER_SNOW,
        Material.POINTED_DRIPSTONE, Material.CACTUS_FLOWER, Material.NETHER_PORTAL, Material.END_PORTAL,
        Material.END_GATEWAY, Material.COBWEB, Material.SCAFFOLDING);

    private RoundSpawns() {}

    static List<Location> find(World world, List<Long> previous) {
        Location spawn = world.getSpawnLocation();
        var border = world.getWorldBorder();
        List<Location> candidates = new ArrayList<>();
        for (int dx = -RADIUS; dx <= RADIUS; dx++) for (int dz = -RADIUS; dz <= RADIUS; dz++) {
            if (dx * dx + dz * dz > RADIUS * RADIUS) continue;
            int x = spawn.getBlockX() + dx, z = spawn.getBlockZ() + dz;
            // Do not generate new terrain just because players ready up.
            if (!world.isChunkGenerated(x >> 4, z >> 4)) continue;
            Block floor = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            int y = floor.getY() + 1;
            if (y <= world.getMinHeight() || y + 1 >= world.getMaxHeight()) continue;
            Location spot = new Location(world, x + 0.5, y, z + 0.5);
            if (border.isInside(spot.clone().add(-0.3, 0, -0.3)) && border.isInside(spot.clone().add(0.3, 0, 0.3))
                && !unsafe(floor) && floor.getBlockData().isFaceSturdy(BlockFace.UP, BlockSupport.FULL)
                && clear(floor.getRelative(0, 1, 0)) && clear(floor.getRelative(0, 2, 0))) candidates.add(spot);
        }
        Collections.shuffle(candidates);
        return assign(candidates, previous);
    }

    static long column(Location spot) {
        return ((long) spot.getBlockX() << 32) | Integer.toUnsignedLong(spot.getBlockZ());
    }

    // Each player forbids one column: their own last start. On a tiny island
    // other players' previous columns may still be the only safe choices.
    static List<Location> assign(List<Location> candidates, List<Long> previous) {
        var old = new HashSet<>(previous);
        if (old.size() == 1) candidates.removeIf(spot -> old.contains(column(spot)));
        int count = previous.size();
        if (candidates.size() < count) return List.of();
        candidates.sort(java.util.Comparator.comparing(spot -> old.contains(column(spot))));
        var chosen = spread(candidates, count);
        for (int i = 0; i < count; i++) {
            Long forbidden = previous.get(i);
            if (forbidden == null || forbidden != column(chosen.get(i))) continue;
            // All chosen columns are distinct. Trading with any player who can
            // take this column fixes i without creating a new conflict for j.
            for (int j = 0; j < count; j++) {
                if (!forbidden.equals(previous.get(j))) {
                    Collections.swap(chosen, i, j);
                    break;
                }
            }
        }
        return chosen;
    }

    // Prefer fresh, shuffled spots that meet the target. If that would leave someone out,
    // choose the remaining spots with the most room instead of reusing a column.
    static List<Location> spread(List<Location> candidates, int count) {
        var remaining = new ArrayList<>(candidates);
        List<Location> chosen = new ArrayList<>();
        double[] nearest = new double[remaining.size()];
        java.util.Arrays.fill(nearest, Double.POSITIVE_INFINITY);
        for (int n = 0; n < count; n++) {
            int best = -1;
            for (int i = 0; i < remaining.size(); i++) {
                if (nearest[i] < 0) continue;
                if (best < 0 || nearest[i] > nearest[best]) best = i;
                if (nearest[i] >= TARGET_DISTANCE_SQUARED) { best = i; break; }
            }
            Location spot = remaining.get(best);
            chosen.add(spot);
            nearest[best] = -1;
            for (int i = 0; i < nearest.length; i++) nearest[i] = Math.min(nearest[i], horizontalSquared(spot, remaining.get(i)));
        }
        return chosen;
    }

    private static double horizontalSquared(Location a, Location b) {
        double dx = a.getX() - b.getX(), dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    private static boolean unsafe(Block block) {
        return HAZARDS.contains(block.getType()) || block.isLiquid()
            || block.getBlockData() instanceof Waterlogged data && data.isWaterlogged();
    }

    private static boolean clear(Block block) {
        return block.isPassable() && !unsafe(block);
    }
}
