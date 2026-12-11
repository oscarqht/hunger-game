package mcai.extensions;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Chest;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

public final class LastPlayerStanding extends JavaPlugin implements Listener {
    private static final String FORM_CHANNEL = "floodgate:form";
    private static final long NOON = 6000L;
    private enum Phase { LOBBY, COUNTDOWN, LIVE, RESETTING }

    private final Map<UUID, Location> anchors = new HashMap<>();
    private final Set<UUID> ready = new HashSet<>();
    private final Map<World, Boolean> previousPvp = new HashMap<>();
    private final Set<UUID> alive = new HashSet<>();
    private final Set<UUID> waiting = new HashSet<>();
    private NamespacedKey previousMode;
    private NamespacedKey lastStart;
    private CameraGuard cameras;
    private World primary;
    private Path primarySave;
    private Path botRoster;
    private Set<String> botNames = Set.of();
    private boolean rosterUnavailable;
    private BedrockForms bedrock;
    private Phase phase = Phase.LOBBY;
    private BukkitTask countdown;
    private FireRing fireRing;
    private RoundLoot loot;
    private ArenaRollback arena;
    private BukkitTask resetTask;
    private String roundResult;
    private boolean placing;
    private boolean lobbyRefreshQueued;
    private int seconds;

    @Override public void onEnable() {
        loot = new RoundLoot(new NamespacedKey(this, "match_loot"));
        arena = new ArenaRollback(loot);
        // These keys live in existing player saves and must survive the plugin rename.
        previousMode = NamespacedKey.fromString("minecraftailastplayerstanding:previous_mode");
        lastStart = NamespacedKey.fromString("minecraftailastplayerstanding:last_start_column");
        try {
            Path config = Path.of(".mcai-last-player-standing");
            if (Files.isRegularFile(config) && !getServer().getWorlds().isEmpty()) {
                World candidate = getServer().getWorlds().getFirst();
                if (candidate.getName().equals(Files.readString(config))) {
                    String camera = "MCAI_Camera";
                    Path rosterConfig = Path.of(".mcai-last-player-standing-roster");
                    if (Files.exists(rosterConfig)) {
                        List<String> settings = Files.readAllLines(rosterConfig);
                        camera = settings.getFirst();
                        if (settings.size() > 1 && !settings.get(1).isEmpty()) botRoster = Path.of(settings.get(1));
                    }
                    cameras = new CameraGuard(this, world -> scoped(candidate, world), camera);
                    getServer().getPluginManager().registerEvents(cameras, this);
                    getServer().getOnlinePlayers().forEach(cameras::sync);
                    if (!refreshBotNames()) return;
                    primary = candidate;
                    primarySave = Path.of(candidate.getName());
                    setPvp(false);
                    Files.writeString(Path.of(".mcai-last-player-standing-ready"), "ready\n");
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not load the managed Hunger Game rule", e);
        }
        if (primary != null && getServer().getPluginManager().isPluginEnabled("floodgate")) {
            bedrock = BedrockForms.connect(task -> {
                if (isEnabled()) getServer().getScheduler().runTask(this, task);
            });
        }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(arena, this);
        getServer().getOnlinePlayers().forEach(this::entered);
    }

    private boolean scoped(Player player) {
        return scoped(player.getWorld());
    }

    private boolean scoped(World world) {
        return primary != null && scoped(primary, world);
    }

    private static boolean scoped(World primary, World world) {
        if (world == primary) return true;
        Path main = primary.getWorldFolder().toPath().toAbsolutePath().normalize();
        Path other = world.getWorldFolder().toPath().toAbsolutePath().normalize();
        return switch (world.getEnvironment()) {
            case NETHER -> other.startsWith(main) || other.equals(main.resolveSibling(main.getFileName() + "_nether"));
            case THE_END -> other.startsWith(main) || other.equals(main.resolveSibling(main.getFileName() + "_the_end"));
            default -> false;
        };
    }

    private void setPvp(World world, boolean enabled) {
        if (!scoped(world)) return;
        previousPvp.computeIfAbsent(world, w -> w.getGameRuleValue(GameRules.PVP));
        world.setGameRule(GameRules.PVP, enabled);
    }

    private void setPvp(boolean enabled) {
        getServer().getWorlds().forEach(world -> setPvp(world, enabled));
    }

    @EventHandler public void onWorldLoad(WorldLoadEvent event) {
        setPvp(event.getWorld(), phase == Phase.LIVE);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        World world = event.getWorld();
        if (world == primary && phase != Phase.LOBBY) {
            if (phase != Phase.RESETTING) reopenLobby("Round ended: the island unloaded.");
            if (phase == Phase.RESETTING) {
                arena.restore(Integer.MAX_VALUE);
                completeReset();
            }
        }
        Boolean previous = previousPvp.remove(world);
        if (previous != null) world.setGameRule(GameRules.PVP, previous);
    }

    private boolean refreshBotNames() {
        if (botRoster == null) return true;
        try (var file = Files.newBufferedReader(botRoster)) {
            var data = JsonParser.parseReader(file);
            var bots = (data.isJsonArray() ? data : data.getAsJsonObject().get("bots")).getAsJsonArray();
            Set<String> names = new HashSet<>();
            for (var bot : bots) names.add(bot.getAsJsonObject().get("name").getAsString().toLowerCase(Locale.ROOT));
            botNames = names;
            rosterUnavailable = false;
            return true;
        } catch (IOException | RuntimeException error) {
            if (!rosterUnavailable) getLogger().warning("Cannot read the configured bot roster; new Hunger Game rounds are paused.");
            rosterUnavailable = true;
            return false;
        }
    }

    private boolean automated(Player player) {
        String name = player.getName().toLowerCase(Locale.ROOT);
        return (cameras != null && cameras.matches(player)) || botNames.contains(name);
    }

    private boolean eligible(Player player) {
        return scoped(player) && !automated(player) && (player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.ADVENTURE);
    }

    private void spectate(Player player) {
        if (eligible(player)) {
            var data = player.getPersistentDataContainer();
            if (!data.has(previousMode, PersistentDataType.STRING)) {
                data.set(previousMode, PersistentDataType.STRING, player.getGameMode().name());
            }
            player.setGameMode(GameMode.SPECTATOR);
        }
    }

    private void restore(Player player) {
        var data = player.getPersistentDataContainer();
        String mode = data.get(previousMode, PersistentDataType.STRING);
        if (mode == null) return;
        if ((cameras == null || !cameras.protectedCamera(player)) && player.getGameMode() == GameMode.SPECTATOR
            && (mode.equals("SURVIVAL") || mode.equals("ADVENTURE"))) {
            player.setGameMode(GameMode.valueOf(mode));
        }
        data.remove(previousMode);
    }

    private void broadcast(Component message) {
        for (Player player : getServer().getOnlinePlayers()) if (scoped(player)) player.sendMessage(message);
    }

    private List<Player> lobbyPlayers() {
        return getServer().getOnlinePlayers().stream().filter(this::eligible).map(Player.class::cast).toList();
    }

    private void updateLobby() {
        if (phase != Phase.LOBBY || placing || primary == null) return;
        if (!refreshBotNames()) { ready.clear(); return; }
        List<Player> players = lobbyPlayers();
        ready.retainAll(players.stream().filter(p -> !p.isDead()).map(Player::getUniqueId).toList());
        if (players.isEmpty()) return;
        for (Player player : players) sendPrompt(player, players.size(), false);
        if (players.size() >= 2 && ready.size() == players.size()) startCountdown(players);
    }

    private void sendPrompt(Player player, int players, boolean explicit) {
        UUID id = player.getUniqueId();
        boolean isReady = ready.contains(id);
        Component progress = Component.text("Hunger Game · " + ready.size() + "/" + players + " ready. ");
        if (players < 2) progress = progress.append(Component.text("At least two players are needed. "));
        String action = isReady ? "unready" : "ready";
        if (bedrock != null && bedrock.isBedrock(id)) {
            player.sendMessage(progress.append(Component.text("Open the menu with /hungergame or type /hungergame " + action + ".")));
            // Paper silently drops plugin messages for channels the client has not
            // registered yet. Floodgate can still return true, consuming the one auto-offer.
            if (player.getListeningPluginChannels().contains(FORM_CHANNEL) && !player.isDead()
                && (explicit || (players >= 2 && !isReady))) {
                bedrock.show(id, isReady, explicit, () -> {
                    if (player.isOnline()) lobbyAction(player, action);
                });
            }
        } else {
            player.sendMessage(progress.append(Component.text(isReady ? "[Unready]" : "[Ready]",
                    isReady ? NamedTextColor.YELLOW : NamedTextColor.GREEN)
                .clickEvent(ClickEvent.runCommand("/hungergame " + action))));
        }
    }

    // Join, quit, respawn and mode events can precede the corresponding player-list/state update.
    private void refreshLobbyNextTick() {
        if (phase != Phase.LOBBY || primary == null || lobbyRefreshQueued) return;
        lobbyRefreshQueued = true;
        getServer().getScheduler().runTask(this, () -> {
            lobbyRefreshQueued = false;
            updateLobby();
        });
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 1) return false;
        String action = args.length == 0 ? "menu" : args[0].toLowerCase(Locale.ROOT);
        if (!action.equals("menu") && !action.equals("ready") && !action.equals("unready")) return false;
        lobbyAction(sender, action);
        return true;
    }

    private void lobbyAction(CommandSender sender, String action) {
        if (!(sender instanceof Player player) || !scoped(player)) {
            sender.sendMessage(Component.text("Hunger Game is only available to players in the approved save."));
        } else if (phase == Phase.RESETTING) {
            player.sendMessage(Component.text("The arena is resetting. You can ready up once it finishes."));
        } else if (phase != Phase.LOBBY) {
            player.sendMessage(Component.text("The roster is locked. You can ready up in the next lobby."));
        } else if (!refreshBotNames()) {
            ready.clear();
            player.sendMessage(Component.text("Hunger Game cannot verify the bot roster right now."));
        } else if (automated(player)) {
            player.sendMessage(Component.text("Only human players can ready up for Hunger Game."));
        } else if (!eligible(player) || player.isDead()) {
            player.sendMessage(Component.text("Join the lobby in Survival or Adventure to ready up."));
        } else if (action.equals("menu")) {
            sendPrompt(player, lobbyPlayers().size(), true);
        } else {
            if (bedrock != null) bedrock.invalidate(player.getUniqueId());
            if (action.equals("ready")) ready.add(player.getUniqueId());
            else ready.remove(player.getUniqueId());
            updateLobby();
        }
    }

    private void startCountdown(List<Player> players) {
        List<Long> previous = players.stream().map(player -> {
            Long last = player.getPersistentDataContainer().get(lastStart, PersistentDataType.LONG);
            if (last == null && player.getWorld() == primary) last = RoundSpawns.column(player.getLocation());
            return last;
        }).toList();
        FireRingRules rules = FireRingRules.load(primarySave, getLogger());
        List<Location> candidates = RoundSpawns.candidates(primary, rules.radius());
        List<Location> starts = RoundSpawns.assign(candidates, previous);
        if (starts.size() != players.size()) {
            reopenLobby("Not enough safe spawn spots near the island spawn. The round did not start.");
            return;
        }
        List<Location> origins = players.stream().map(Player::getLocation).toList();
        placing = true;
        try {
            for (int i = 0; i < players.size(); i++) {
                Player player = players.get(i);
                Location start = starts.get(i);
                start.setYaw(origins.get(i).getYaw());
                start.setPitch(origins.get(i).getPitch());
                player.leaveVehicle();
                if (!player.teleport(start) || !samePosition(start, player.getLocation())) {
                    for (int j = 0; j <= i; j++) players.get(j).teleport(origins.get(j));
                    reopenLobby("Could not place every contestant safely. The round did not start.");
                    return;
                }
            }
        } finally {
            placing = false;
        }
        if (bedrock != null) bedrock.clear();
        phase = Phase.COUNTDOWN;
        arena.begin(primary, rules.radius());
        ready.clear();
        for (int i = 0; i < players.size(); i++) {
            Player player = players.get(i);
            alive.add(player.getUniqueId());
            anchors.put(player.getUniqueId(), starts.get(i));
            player.getPersistentDataContainer().set(lastStart, PersistentDataType.LONG, RoundSpawns.column(starts.get(i)));
            var inventory = player.getInventory();
            inventory.clear();
            inventory.setArmorContents(null);
            inventory.setItemInOffHand(null);
            player.setItemOnCursor(null);
            player.closeInventory();
            inventory.clear();
            player.setVelocity(new Vector());
            player.setFallDistance(0);
        }
        loot.scatter(candidates, starts);
        String ringSummary = "Fire ring: " + rules.radius() + " blocks, shrinks every " + rules.secondsPerBlock()
            + "s, closes at " + rules.durationText() + ".";
        for (Player player : getServer().getOnlinePlayers()) if (scoped(player)) player.sendMessage(Component.text(ringSummary));
        seconds = 5;
        cue(Integer.toString(seconds), false);
        countdown = getServer().getScheduler().runTaskTimer(this, () -> {
            if (--seconds > 0) cue(Integer.toString(seconds), false);
            else {
                stopCountdown();
                for (UUID id : alive) {
                    Player player = getServer().getPlayer(id);
                    if (player != null && !player.isDead() && eligible(player)) {
                        player.setHealth(player.getAttribute(Attribute.MAX_HEALTH).getValue());
                        player.setFoodLevel(20);
                    }
                }
                phase = Phase.LIVE;
                primary.setTime(NOON);
                setPvp(true);
                cue("Go!", true);
                fireRing = new FireRing(this, primary, alive, rules,
                    id -> bedrock != null && bedrock.isBedrock(id), () -> finishLiveRound(rules));
            }
        }, 20L, 20L);
    }

    private void cue(String value, boolean go) {
        Component message = Component.text(value, go ? NamedTextColor.GREEN : NamedTextColor.GOLD);
        var times = Title.Times.times(java.time.Duration.ZERO, java.time.Duration.ofMillis(850), java.time.Duration.ofMillis(100));
        for (Player player : getServer().getOnlinePlayers()) if (scoped(player)) {
            player.showTitle(Title.title(message, Component.empty(), times));
            player.sendMessage(message);
            player.playSound(player.getLocation(), go ? Sound.BLOCK_NOTE_BLOCK_CHIME : Sound.BLOCK_NOTE_BLOCK_HAT,
                1f, go ? 1.5f : 1f);
        }
    }

    private void stopCountdown() {
        if (countdown != null) countdown.cancel();
        countdown = null;
        anchors.clear();
    }

    private boolean frozen(Player player) {
        return phase == Phase.COUNTDOWN && alive.contains(player.getUniqueId());
    }

    private static boolean samePosition(Location a, Location b) {
        return b != null && a.getWorld() == b.getWorld() && a.distanceSquared(b) < 0.000001;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location anchor = anchors.get(event.getPlayer().getUniqueId());
        Location to = event.getTo();
        if (anchor == null || samePosition(anchor, to)) return;
        Location fixed = anchor.clone();
        fixed.setYaw(to.getYaw());
        fixed.setPitch(to.getPitch());
        event.setTo(fixed);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        // Paper applies a rewritten move destination via a teleport. Allow the anchor,
        // including its new look direction, but never allow a different position.
        Location anchor = anchors.get(event.getPlayer().getUniqueId());
        if ((anchor != null && !samePosition(anchor, event.getTo()))
            || blocksLiveTravel(event.getPlayer(), event.getTo())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        if (frozen(event.getPlayer()) || blocksLiveTravel(event.getPlayer(), event.getTo())) event.setCancelled(true);
    }

    private boolean blocksLiveTravel(Player player, Location to) {
        return phase == Phase.LIVE && alive.contains(player.getUniqueId())
            && (to == null || to.getWorld() != primary);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMount(EntityMountEvent event) {
        if (event.getEntity() instanceof Player player && frozen(player)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player) || !scoped(player)) return;
        if ((phase == Phase.RESETTING && arena.inside(player.getLocation().getBlock())) || frozen(player) || (event.getDamageSource().getCausingEntity() instanceof Player attacker
            && !attacker.equals(player) && (phase != Phase.LIVE || !alive.contains(attacker.getUniqueId())
                || !alive.contains(player.getUniqueId()) || alive.size() < 2))) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChestPlace(BlockPlaceEvent event) {
        // Keep existing/player-built chests from merging with a temporary chest.
        var block = event.getBlockPlaced();
        if (block.getType() == Material.CHEST && loot.nextToMatchChest(block)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChestOpen(InventoryOpenEvent event) {
        if (phase == Phase.COUNTDOWN && event.getInventory().getHolder() instanceof Chest chest && loot.owns(chest)) {
            event.setCancelled(true);
        }
    }

    private void finishIfReady() {
        if ((phase != Phase.COUNTDOWN && phase != Phase.LIVE) || alive.size() > 1) return;
        if (phase == Phase.COUNTDOWN) {
            reopenLobby("Countdown cancelled: fewer than two contestants remain.");
        } else {
            Player winner = alive.isEmpty() ? null : getServer().getPlayer(alive.iterator().next());
            reopenLobby(winner == null ? "Round ended with no survivor." : winner.getName() + " wins!");
        }
    }

    private void finishLiveRound(FireRingRules rules) {
        if (alive.size() > 1) reopenLobby("Draw! Multiple contestants survived " + rules.durationText() + ".");
        else finishIfReady();
    }

    private void stopFireRing() {
        if (fireRing != null) fireRing.stop();
        fireRing = null;
    }

    private void reopenLobby(String message) {
        stopFireRing();
        stopCountdown();
        if (bedrock != null) bedrock.clear();
        phase = Phase.RESETTING;
        roundResult = message;
        ready.clear();
        alive.clear();
        setPvp(false);
        arena.finish();
        loot.clear();
        if (!arena.pending()) {
            arena.restore(0);
            completeReset();
            return;
        }
        broadcast(Component.text("Resetting the Hunger Game arena…"));
        resetTask = getServer().getScheduler().runTaskTimer(this, () -> {
            try {
                if (!arena.restore(ArenaRollback.BATCH)) return;
            } catch (RuntimeException e) {
                resetTask.cancel();
                resetTask = null;
                getLogger().log(Level.SEVERE, "Could not reset the Hunger Game arena; new rounds remain paused", e);
                broadcast(Component.text("The arena could not be reset. New rounds are paused."));
                return;
            }
            completeReset();
        }, 1L, 1L);
    }

    private void completeReset() {
        if (resetTask != null) resetTask.cancel();
        resetTask = null;
        phase = Phase.LOBBY;
        waiting.clear();
        for (Player player : getServer().getOnlinePlayers()) {
            if (scoped(player)) player.clearTitle();
            restore(player);
        }
        broadcast(Component.text(roundResult));
        roundResult = null;
        refreshLobbyNextTick();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        UUID id = player.getUniqueId();
        if (phase == Phase.LOBBY) {
            if (bedrock != null) bedrock.forget(id);
            if (ready.remove(id)) refreshLobbyNextTick();
            return;
        }
        if (!alive.remove(id)) return;
        anchors.remove(id);
        waiting.add(id);
        getServer().getScheduler().runTask(this, () -> {
            finishIfReady();
            if (player.isOnline() && player.isDead()) player.spigot().respawn();
        });
    }

    @EventHandler public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        getServer().getScheduler().runTask(this, () -> { if (player.isOnline()) entered(player); });
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        if (primary != null && phase != Phase.LOBBY && scoped(event.getPlayer())) refreshBotNames();
        entered(event.getPlayer());
    }
    @EventHandler public void onRegisterChannel(PlayerRegisterChannelEvent event) {
        // Geyser advertises this after login and queues forms until Bedrock finishes spawning.
        if (bedrock != null && FORM_CHANNEL.equals(event.getChannel()) && scoped(event.getPlayer())) refreshLobbyNextTick();
    }

    @EventHandler public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        // Some world changes (e.g. another plugin bypassing teleport events) cannot be cancelled.
        if (blocksLiveTravel(player, player.getLocation()) && player.teleport(primary.getSpawnLocation())) return;
        entered(player);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onModeChange(PlayerGameModeChangeEvent event) {
        Player player = event.getPlayer();
        if (scoped(player)) getServer().getScheduler().runTask(this, () -> {
            if (player.isOnline()) entered(player);
        });
    }

    private void entered(Player player) {
        if (placing) return;
        if (primary == null) { restore(player); return; }
        UUID id = player.getUniqueId();
        if (!eligible(player)) {
            ready.remove(id);
            if (bedrock != null) bedrock.forget(id);
        }
        if (phase != Phase.LOBBY) {
            if (!eligible(player) && alive.remove(id)) {
                anchors.remove(id);
                waiting.add(id);
                finishIfReady();
            }
            if (phase != Phase.LOBBY && eligible(player) && !alive.contains(id)) {
                if (waiting.add(id)) player.sendMessage(Component.text("Round in progress. You’re spectating until the next lobby."));
                spectate(player);
                return;
            }
            if (phase != Phase.LOBBY && scoped(player) && waiting.contains(id)) return;
        }
        restore(player);
        refreshLobbyNextTick();
    }

    @EventHandler public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        restore(player);
        if (bedrock != null) bedrock.forget(id);
        ready.remove(id);
        if (alive.remove(id)) {
            anchors.remove(id);
            waiting.add(id);
            finishIfReady();
        }
        refreshLobbyNextTick();
    }

    @Override public void onDisable() {
        stopFireRing();
        if (resetTask != null) resetTask.cancel();
        if (arena != null) {
            arena.finish();
            arena.restore(Integer.MAX_VALUE);
        }
        if (loot != null) loot.clear();
        if (bedrock != null) bedrock.clear();
        stopCountdown();
        if (previousMode != null) getServer().getOnlinePlayers().forEach(this::restore);
        previousPvp.forEach((world, value) -> world.setGameRule(GameRules.PVP, value));
    }
}
