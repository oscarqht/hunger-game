package mcai.extensions;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Round-local, main-thread renderer. Never loads chunks or changes terrain. */
final class FireRingVisuals {
    static final int MAX_BLOCK_CHECKS = 4096;
    static final int MAX_CAVE_EMISSIONS = 1280;
    static final int MAX_CAVE_EMISSIONS_PER_VIEWER = 160;
    private static final int CAVE_RANGE = 24;
    private static final int DENSE_RANGE = 10;
    private static final HeightMap SURFACE = HeightMap.MOTION_BLOCKING_NO_LEAVES;

    private record Column(int x, int z) {}
    private record Sample(double x, double z, Column column) {}
    private record Nearby(Sample sample, double distanceSquared) {}
    private record Flame(Sample sample, int y, double distanceSquared) {}
    private record Cavities(int top, int expires, BitSet air) {}

    private final World world;
    private final int bottom;
    private final Predicate<UUID> isBedrock;
    private final NativeFireDisplays displays;
    private final Map<Column, Cavities> cache = new HashMap<>();
    private List<Sample> samples = List.of();
    private int radius = -1;
    private int frame;
    private int checksLeft;
    private boolean stopped;

    FireRingVisuals(Plugin plugin, World world, Predicate<UUID> isBedrock) {
        this.world = world;
        this.isBedrock = isBedrock;
        displays = new NativeFireDisplays(plugin, world);
        bottom = world.getMinHeight();
    }

    void stop() {
        stopped = true; // Damage can synchronously end the round from inside FireRing.update.
        displays.clear();
    }

    void render(int radius) {
        if (stopped) return;
        if (this.radius != radius) {
            this.radius = radius;
            samples = samples(radius);
            cache.clear();
        }
        frame++;
        checksLeft = MAX_BLOCK_CHECKS;
        var viewers = world.getPlayers();
        var bedrock = new ArrayList<Player>();
        var java = new HashSet<Player>();
        for (Player viewer : viewers) {
            if (isBedrock.test(viewer.getUniqueId())) bedrock.add(viewer);
            else java.add(viewer);
        }
        var visible = new HashMap<NativeFireDisplays.Cell, Set<Player>>();
        if (viewers.isEmpty()) {
            displays.clear();
            return;
        }
        var heights = new HashMap<Column, Integer>();
        for (Sample sample : samples) {
            Column column = sample.column();
            if (!world.isChunkLoaded(column.x() >> 4, column.z() >> 4)) {
                cache.remove(column);
                continue;
            }
            // This height map includes water. Keep the surface flames in a low band above it.
            int top = heights.computeIfAbsent(column, c -> world.getHighestBlockYAt(c.x(), c.z(), SURFACE));
            if (!bedrock.isEmpty()) world.spawnParticle(Particle.FLAME, bedrock, null,
                sample.x(), top + 1.5, sample.z(), 5, 0.12, 0.10, 0.12, 0.014, null);
            if (!java.isEmpty() && top + 1 < world.getMaxHeight()) {
                visible.put(cell(column, top + 1), java);
            }
        }
        int emissionsLeft = MAX_CAVE_EMISSIONS;
        // Rotate who goes first so the same viewers don't always win a shared budget.
        int first = Math.floorMod(frame, viewers.size());
        for (int i = 0; i < viewers.size() && emissionsLeft > 0; i++) {
            var viewer = viewers.get((first + i) % viewers.size());
            int viewerBudget = Math.min(MAX_CAVE_EMISSIONS_PER_VIEWER, emissionsLeft);
            boolean particles = !java.contains(viewer);
            int phase = particles ? frame : 0; // Don't flicker between block displays every frame.
            var flames = caveFlames(viewer.getEyeLocation(), heights, phase, !particles);
            int count = Math.min(viewerBudget, flames.size());
            int dense = flames.size() <= count ? count : (count * 7 + 7) / 10;
            for (int j = 0; j < count; j++) {
                // Reserve most packets for the closest part, with the rest spread across
                // the distant wall rather than cutting off a large cavern abruptly.
                int index = j < dense ? j : distantIndex(j - dense, count - dense, flames.size() - dense, phase) + dense;
                Flame f = flames.get(index);
                if (particles) {
                    viewer.spawnParticle(Particle.FLAME, f.sample().x(), f.y() + 0.5, f.sample().z(),
                        2, 0.08, 0.16, 0.08, 0.008);
                } else {
                    var cell = cell(f.sample().column(), f.y());
                    visible.computeIfAbsent(cell, key -> new HashSet<>()).add(viewer);
                }
                emissionsLeft--;
            }
        }
        displays.render(visible);
    }

    private static NativeFireDisplays.Cell cell(Column column, int y) {
        return new NativeFireDisplays.Cell(column.x(), y, column.z());
    }

    private List<Flame> caveFlames(Location eye, Map<Column, Integer> heights, int phase, boolean nativeFire) {
        if (Math.abs(Math.hypot(eye.getX(), eye.getZ()) - radius) >= CAVE_RANGE) return List.of();
        var nearby = new ArrayList<Nearby>();
        for (Sample sample : samples) {
            double dx = sample.x() - eye.getX(), dz = sample.z() - eye.getZ();
            double horizontal = dx * dx + dz * dz;
            if (horizontal < CAVE_RANGE * CAVE_RANGE) nearby.add(new Nearby(sample, horizontal));
        }
        nearby.sort(Comparator.comparingDouble(Nearby::distanceSquared));
        var flames = new ArrayList<Flame>();
        var visited = new HashSet<Column>();
        for (Nearby near : nearby) {
            Sample sample = near.sample();
            Column column = sample.column();
            if (nativeFire && !visited.add(column)) continue;
            Integer top = heights.get(column);
            if (top == null || top < eye.getY() - CAVE_RANGE || bottom > eye.getY() + CAVE_RANGE) continue;
            Cavities cavities = cavities(column, top);
            if (cavities == null) continue;
            int lo = Math.max(0, (int) Math.floor(eye.getY() - CAVE_RANGE) - bottom);
            int hi = (int) Math.ceil(eye.getY() + CAVE_RANGE) - bottom;
            for (int bit = cavities.air().nextSetBit(lo); bit >= 0 && bit <= hi; bit = cavities.air().nextSetBit(bit + 1)) {
                int y = bit + bottom;
                double dy = y + 0.5 - eye.getY();
                double distance = near.distanceSquared() + dy * dy;
                if (distance >= CAVE_RANGE * CAVE_RANGE) continue;
                // Thin distant layers, alternating parity so no open layer is permanently skipped.
                if (!nativeFire && distance > DENSE_RANGE * DENSE_RANGE && ((y + column.x() + column.z() + phase) & 1) != 0) continue;
                flames.add(new Flame(sample, y, distance));
            }
        }
        // Prioritize whole nearby columns for displays, so stable sampling doesn't cut off
        // a cave's ceiling or floor. Keep the original distance sort for particles.
        if (!nativeFire) flames.sort(Comparator.comparingDouble(Flame::distanceSquared));
        return flames;
    }

    private Cavities cavities(Column column, int top) {
        Cavities old = cache.get(column);
        if (old != null && old.top() == top && old.expires() > frame) return old;
        int layers = top - bottom;
        if (layers <= 0 || layers > checksLeft) return null;
        checksLeft -= layers;
        BitSet air = scanAir(bottom, top, y -> world.getBlockAt(column.x(), y, column.z()).getType().isAir());
        // Stagger rescans; digging and filling are picked up without listening to every block event.
        var snapshot = new Cavities(top, frame + 12 + Math.floorMod(column.hashCode(), 8), air);
        cache.put(column, snapshot);
        return snapshot;
    }

    static int distantIndex(int slot, int slots, int candidates, int frame) {
        int start = slot * candidates / slots;
        int end = (slot + 1) * candidates / slots;
        return start + Math.floorMod(frame, end - start);
    }

    static BitSet scanAir(int bottom, int top, IntPredicate isAir) {
        var air = new BitSet(top - bottom);
        for (int y = bottom; y < top; y++) if (isAir.test(y)) air.set(y - bottom);
        return air;
    }

    private static List<Sample> samples(int radius) {
        int count = (int) Math.ceil(2 * Math.PI * radius);
        var result = new ArrayList<Sample>(count);
        for (int i = 0; i < count; i++) {
            double angle = 2 * Math.PI * i / count;
            double x = radius * Math.cos(angle), z = radius * Math.sin(angle);
            result.add(new Sample(x, z, new Column(Location.locToBlock(x), Location.locToBlock(z))));
        }
        return result;
    }
}
