package mcai.extensions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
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
    private static final int TARGET_DISTANCE_SQUARED = 24 * 24;
    private static final int SAFE_DROP = 3;
    private static final int PIT_DEPTH = 5;
    private static final int PIT_SCAN = 6;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final Set<Material> HAZARDS = EnumSet.of(Material.LAVA, Material.WATER, Material.BUBBLE_COLUMN,
        Material.FIRE, Material.SOUL_FIRE, Material.MAGMA_BLOCK, Material.CACTUS, Material.CAMPFIRE,
        Material.SOUL_CAMPFIRE, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE, Material.POWDER_SNOW,
        Material.POINTED_DRIPSTONE, Material.CACTUS_FLOWER, Material.NETHER_PORTAL, Material.END_PORTAL,
        Material.END_GATEWAY, Material.COBWEB, Material.SCAFFOLDING);

    private RoundSpawns() {}

    static List<Location> candidates(World world, int ringRadius) {
        Location spawn = world.getSpawnLocation();
        var border = world.getWorldBorder();
        var terrain = new Surface(world);
        List<Location> candidates = new ArrayList<>();
        for (int dx = -RADIUS; dx <= RADIUS; dx++) for (int dz = -RADIUS; dz <= RADIUS; dz++) {
            if (dx * dx + dz * dz > RADIUS * RADIUS) continue;
            int x = spawn.getBlockX() + dx, z = spawn.getBlockZ() + dz;
            Location spot = new Location(world, x + 0.5, 0, z + 0.5);
            if (FireRing.outside(spot.getX(), spot.getZ(), ringRadius)
                || !border.isInside(spot.clone().add(-0.3, 0, -0.3))
                || !border.isInside(spot.clone().add(0.3, 0, 0.3))) continue;
            Block floor = terrain.floor(x, z);
            if (floor == null) continue;
            int y = floor.getY() + 1;
            if (y <= world.getMinHeight() || y + 1 >= world.getMaxHeight()) continue;
            if (!unsafe(floor) && (!floor.getType().hasGravity()
                    || floor.getRelative(BlockFace.DOWN).getBlockData().isFaceSturdy(BlockFace.UP, BlockSupport.FULL))
                && floor.getBlockData().isFaceSturdy(BlockFace.UP, BlockSupport.FULL)
                && clear(floor.getRelative(0, 1, 0)) && clear(floor.getRelative(0, 2, 0))
                && terrain.safeSurroundings(x, y, z)) {
                spot.setY(y);
                candidates.add(spot);
            }
        }
        Collections.shuffle(candidates);
        return candidates;
    }

    private static final class Surface {
        private final World world;
        private final HashMap<Long, Boolean> generated = new HashMap<>();
        private final HashMap<Long, Block> floors = new HashMap<>();

        Surface(World world) { this.world = world; }

        Block floor(int x, int z) {
            // Do not generate new terrain just because players ready up.
            int cx = x >> 4, cz = z >> 4;
            if (!generated.computeIfAbsent(column(cx, cz), key -> world.isChunkGenerated(cx, cz))) return null;
            return floors.computeIfAbsent(column(x, z), key -> world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES));
        }

        boolean safeSurroundings(int x, int y, int z) {
            int walls = 0;
            for (int[] side : SIDES) {
                int nx = x + side[0], nz = z + side[1];
                Block neighbor = floor(nx, nz);
                if (neighbor == null || neighbor.getY() < y - 1 - SAFE_DROP
                    || unsafe(world.getBlockAt(nx, y - 1, nz)) || unsafe(world.getBlockAt(nx, y, nz))
                    || unsafe(world.getBlockAt(nx, y + 1, nz))) return false;
                // Reject exposed pit bottoms bounded by high terrain on most sides.
                for (int step = 1; step <= PIT_SCAN; step++) {
                    Block rim = floor(x + side[0] * step, z + side[1] * step);
                    if (rim == null) break;
                    if (rim.getY() - (y - 1) >= PIT_DEPTH) { walls++; break; }
                }
            }
            return walls < 3;
        }
    }

    static long column(Location spot) {
        return column(spot.getBlockX(), spot.getBlockZ());
    }

    private static long column(int x, int z) {
        return ((long) x << 32) | Integer.toUnsignedLong(z);
    }

    // Each player forbids one column: their own last start. On a tiny island
    // other players' previous columns may still be the only safe choices.
    static List<Location> assign(List<Location> candidates, List<Long> previous) {
        candidates = new ArrayList<>(candidates);
        var old = new HashSet<>(previous);
        if (old.size() == 1) candidates.removeIf(spot -> old.contains(column(spot)));
        int count = previous.size();
        if (candidates.size() < count) return List.of();
        candidates.sort(java.util.Comparator.comparing(spot -> old.contains(column(spot))));
        var chosen = spread(candidates, count);
        double spacing = minimumSpacing(chosen);
        // A single greedy start can get stuck even when more room is available.
        // Retry with other shuffled seeds, keeping the best safe arrangement.
        for (int i = 1; spacing < TARGET_DISTANCE_SQUARED && i < Math.min(8, candidates.size()); i++) {
            Collections.swap(candidates, 0, i);
            var alternative = spread(candidates, count);
            Collections.swap(candidates, 0, i);
            double distance = minimumSpacing(alternative);
            if (distance > spacing) {
                chosen = alternative;
                spacing = distance;
            }
        }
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

    private static double minimumSpacing(List<Location> spots) {
        double min = Double.POSITIVE_INFINITY;
        for (int i = 0; i < spots.size(); i++) for (int j = 0; j < i; j++) {
            min = Math.min(min, horizontalSquared(spots.get(i), spots.get(j)));
        }
        return min;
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
