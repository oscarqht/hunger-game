package mcai.extensions;

import com.destroystokyo.paper.event.block.BlockDestroyEvent;
import io.papermc.paper.event.block.BlockBreakBlockEvent;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.CauldronLevelChangeEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.FluidLevelChangeEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.block.MoistureChangeEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;

/** First state per block, scoped to the opening fire ring in the approved Overworld. */
final class ArenaRollback implements Listener {
    private static final int MAX_CHANGES = 8192;
    static final int BATCH = 256;
    private final LinkedHashMap<Block, BlockData> before = new LinkedHashMap<>();
    private final HashSet<Entity> pendingBlocks = new HashSet<>();
    private final RoundLoot loot;
    private World world;
    private int radius;
    private boolean restoring;

    ArenaRollback(RoundLoot loot) { this.loot = loot; }

    void begin(World world, int radius) {
        this.world = world;
        this.radius = radius;
    }

    boolean pending() { return !before.isEmpty(); }

    void finish() {
        restoring = true;
        // Do not let lit TNT or airborne blocks from this round mutate the next lobby.
        pendingBlocks.forEach(entity -> { if (entity.isValid()) entity.remove(); });
        pendingBlocks.clear();
    }

    boolean restore(int budget) {
        var entries = before.reversed().entrySet().iterator();
        while (budget-- > 0 && entries.hasNext()) {
            var entry = entries.next();
            // Updating without physics avoids writing past the arena boundary or
            // restarting a cascade while other affected blocks are still unrestored.
            entry.getKey().setBlockData(entry.getValue(), false);
            entries.remove();
        }
        if (pending()) return false;
        world = null;
        restoring = false;
        return true;
    }

    boolean inside(Block block) {
        return world == block.getWorld() && !FireRing.outside(block.getX() + 0.5, block.getZ() + 0.5, radius);
    }

    private boolean match(BlockState state) {
        return state instanceof Chest chest && loot.owns(chest);
    }

    private boolean protectedTile(BlockState state) {
        // Never copy an existing tile inventory into the journal: breaking or
        // exploding it could duplicate items on restore. Match loot is separate.
        return state instanceof TileState && !before.containsKey(state.getBlock()) && !match(state);
    }

    private boolean record(List<BlockState> states) {
        var fresh = new LinkedHashMap<Block, BlockData>();
        for (BlockState state : states) {
            Block block = state.getBlock();
            if (!inside(block)) continue;
            if (restoring || protectedTile(state)) return false;
            if (!before.containsKey(block) && !match(state)) fresh.put(block, state.getBlockData());
            if (before.size() + fresh.size() > MAX_CHANGES) return false;
        }
        before.putAll(fresh);
        return true;
    }

    private void one(Cancellable event, Block block) {
        if (inside(block) && !record(List.of(block.getState()))) event.setCancelled(true);
    }

    private void changes(Cancellable event, List<BlockState> proposed) {
        if (world == null) return;
        List<BlockState> originals = proposed.stream().map(BlockState::getBlock).filter(this::inside)
            .map(Block::getState).toList();
        if (!record(originals)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void place(BlockPlaceEvent event) {
        if (world == null || !event.canBuild()) return;
        var states = event instanceof BlockMultiPlaceEvent multi ? multi.getReplacedBlockStates()
            : List.of(event.getBlockReplacedState());
        if (states.stream().map(BlockState::getBlock).anyMatch(block -> inside(block) && block.getState() instanceof TileState)
            || !record(states)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void breakBlock(BlockBreakEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void pendingBlock(EntitySpawnEvent event) {
        Entity entity = event.getEntity();
        if ((entity instanceof TNTPrimed || entity instanceof FallingBlock) && inside(entity.getLocation().getBlock())) {
            pendingBlocks.removeIf(previous -> !previous.isValid());
            pendingBlocks.add(entity);
        }
    }

    private void explosion(List<Block> blocks) {
        if (world == null) return;
        // Leave outside effects unchanged and remove only protected or unjournalable targets.
        blocks.removeIf(block -> inside(block) && !record(List.of(block.getState())));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void explode(EntityExplodeEvent event) { explosion(event.blockList()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void explodeBlock(BlockExplodeEvent event) {
        var source = event.getExplodedBlockState();
        if (source != null && inside(source.getBlock()) && !record(List.of(source))) {
            event.setCancelled(true);
            return;
        }
        explosion(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void flow(BlockFromToEvent event) {
        if (inside(event.getBlock()) != inside(event.getToBlock())) event.setCancelled(true);
        else one(event, event.getToBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void fluidLevel(FluidLevelChangeEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void moisture(MoistureChangeEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void fill(PlayerBucketFillEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void empty(PlayerBucketEmptyEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void burn(BlockBurnEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void ignite(BlockIgniteEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void prime(TNTPrimeEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void decay(LeavesDecayEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void fade(BlockFadeEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void form(BlockFormEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void entityForm(EntityBlockFormEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void grow(BlockGrowEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void spread(BlockSpreadEvent event) {
        if (inside(event.getSource()) && !inside(event.getBlock())) event.setCancelled(true);
        else one(event, event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void level(CauldronLevelChangeEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void entityChange(EntityChangeBlockEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void destroy(BlockDestroyEvent event) { one(event, event.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void brokenByBlock(BlockBreakBlockEvent event) {
        // This Paper notification cannot be cancelled (e.g. flowing water breaks a plant).
        // The preceding cancellable flow/piston event handles capacity and protection.
        Block block = event.getBlock();
        if (inside(block) && !restoring) record(List.of(block.getState()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void fertilize(BlockFertilizeEvent event) { changes(event, event.getBlocks()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void structure(StructureGrowEvent event) { changes(event, event.getBlocks()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void absorb(SpongeAbsorbEvent event) { changes(event, event.getBlocks()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void portal(PortalCreateEvent event) { changes(event, event.getBlocks()); }

    private void piston(BlockPistonEvent event, List<Block> moved) {
        // A moving piston uses transient block entities, so don't let it start
        // a move touching the arena (checking both possible movement directions).
        var head = event.getDirection();
        if (inside(event.getBlock()) || inside(event.getBlock().getRelative(head))
            || moved.stream().anyMatch(block -> inside(block) || inside(block.getRelative(head))
                || inside(block.getRelative(head.getOppositeFace())))) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void extend(BlockPistonExtendEvent event) { piston(event, event.getBlocks()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void retract(BlockPistonRetractEvent event) { piston(event, event.getBlocks()); }
}
