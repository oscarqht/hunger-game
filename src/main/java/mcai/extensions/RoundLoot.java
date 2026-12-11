package mcai.extensions;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

final class RoundLoot {
    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};
    private static final Material[][] WEAPONS = {
        {Material.WOODEN_SWORD, Material.WOODEN_AXE, Material.STONE_SWORD, Material.STONE_AXE},
        {Material.IRON_SWORD, Material.IRON_AXE}, {Material.DIAMOND_SWORD, Material.DIAMOND_AXE}
    };
    private static final Material[][] ARMOR = {
        {Material.LEATHER_HELMET, Material.LEATHER_CHESTPLATE, Material.LEATHER_LEGGINGS, Material.LEATHER_BOOTS,
            Material.CHAINMAIL_HELMET, Material.CHAINMAIL_CHESTPLATE, Material.CHAINMAIL_LEGGINGS, Material.CHAINMAIL_BOOTS},
        {Material.IRON_HELMET, Material.IRON_CHESTPLATE, Material.IRON_LEGGINGS, Material.IRON_BOOTS},
        {Material.DIAMOND_HELMET, Material.DIAMOND_CHESTPLATE, Material.DIAMOND_LEGGINGS, Material.DIAMOND_BOOTS}
    };
    private static final Material[] FOOD = {Material.BREAD, Material.APPLE, Material.COOKED_BEEF,
        Material.COOKED_CHICKEN, Material.BAKED_POTATO, Material.CARROT};

    private final NamespacedKey marker;
    private final Map<Block, BlockData> placed = new LinkedHashMap<>();
    private Set<Long> previousColumns = Set.of();
    private String round;

    RoundLoot(NamespacedKey marker) { this.marker = marker; }

    void scatter(List<Location> candidates, List<Location> starts) {
        round = UUID.randomUUID().toString();
        int target = Math.min(24, 8 + 2 * starts.size());
        Set<Long> columns = new HashSet<>();
        // Prefer entirely new sites. If the terrain is tight, reuse only as needed.
        for (boolean reuse : new boolean[] {false, true}) for (Location at : candidates) {
            if (placed.size() >= target) break;
            long column = RoundSpawns.column(at);
            if (previousColumns.contains(column) != reuse || starts.stream().anyMatch(start -> nearby(start, at, 4))) continue;
            Block block = at.getBlock();
            if (placed.keySet().stream().anyMatch(other -> nearby(other.getLocation(), block.getLocation(), 16))
                || !block.isEmpty() || !block.getRelative(BlockFace.UP).isEmpty()
                || isChest(block.getRelative(BlockFace.DOWN))) continue;
            boolean adjacent = false;
            for (BlockFace side : SIDES) {
                if (isChest(block.getRelative(side))) { adjacent = true; break; }
            }
            if (adjacent) continue;
            BlockData original = block.getBlockData();
            block.setType(Material.CHEST, false);
            Chest chest = (Chest) block.getState();
            chest.getPersistentDataContainer().set(marker, PersistentDataType.STRING, round);
            chest.update();
            roll(ThreadLocalRandom.current()).forEach(chest.getBlockInventory()::setItem);
            placed.put(block, original);
            columns.add(column);
        }
        if (!columns.isEmpty()) previousColumns = columns;
    }

    static Map<Integer, ItemStack> roll(RandomGenerator random) {
        Map<Integer, ItemStack> items = new LinkedHashMap<>();
        int gear = random.nextInt(3, 6);
        for (int i = 0; i < gear; i++) {
            int chance = random.nextInt(100);
            int tier = chance < 12 ? 2 : chance < 62 ? 1 : 0;
            add(items, random, (i == 0 || i > 1 && random.nextBoolean() ? WEAPONS : ARMOR)[tier], 1);
        }
        add(items, random, FOOD, random.nextInt(2, 6));
        return items;
    }

    private static void add(Map<Integer, ItemStack> items, RandomGenerator random, Material[] pool, int count) {
        int slot;
        do { slot = random.nextInt(27); } while (items.containsKey(slot));
        items.put(slot, new ItemStack(pool[random.nextInt(pool.length)], count));
    }

    private static boolean nearby(Location a, Location b, int distanceSquared) {
        double dx = a.getX() - b.getX(), dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz < distanceSquared;
    }

    private static boolean isChest(Block block) {
        return block.getType() == Material.CHEST || block.getType() == Material.TRAPPED_CHEST;
    }

    boolean nextToMatchChest(Block block) {
        for (BlockFace side : SIDES) {
            Block other = block.getRelative(side);
            if (placed.containsKey(other) && other.getState() instanceof Chest chest && owns(chest)) return true;
        }
        return false;
    }

    boolean owns(Chest chest) {
        return round != null && round.equals(chest.getPersistentDataContainer().get(marker, PersistentDataType.STRING));
    }

    void clear() {
        placed.forEach((block, original) -> {
            // A broken/replaced chest is no longer ours, even at the same coordinates.
            if (block.getState() instanceof Chest chest && owns(chest)) block.setBlockData(original, false);
        });
        placed.clear();
        round = null;
    }
}
