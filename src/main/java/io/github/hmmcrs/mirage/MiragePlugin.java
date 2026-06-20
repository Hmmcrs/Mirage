package io.github.hmmcrs.mirage;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class MiragePlugin extends JavaPlugin implements Listener {

    private static final String COMMAND_NAME = "mirage";
    private static final String ADMIN_PERMISSION = "mirage.admin";

    private MaskManager maskManager;
    private Set<Material> hiddenMaterials;
    private Set<EntityType> hiddenEntities;
    private Set<String> enabledWorlds;
    private double revealDistance;
    private int searchRadius;
    private boolean requireSolidMask;
    private int rescanRadiusChunks;
    private int rescanIntervalTicks;
    private boolean debug;
    private BukkitTask rescanTask;

    private final Map<UUID, Long> lastMoveRefreshTick = new HashMap<>();
    private static final long MOVE_REFRESH_COOLDOWN_TICKS = 8L;
    private static final int MOVE_REFRESH_DISTANCE_THRESHOLD = 4;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadLocalConfig();

        this.maskManager = createMaskManager();

        Bukkit.getPluginManager().registerEvents(this, this);
        startRescanTask();

        Bukkit.getScheduler().runTaskLater(this, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (maskManager.isWorldEnabled(player.getWorld())) {
                    maskManager.bootstrapPlayer(player);
                }
            }
        }, 20L);

        getLogger().info("Mirage enabled.");
    }

    @Override
    public void onDisable() {
        if (rescanTask != null) {
            rescanTask.cancel();
            rescanTask = null;
        }

        if (maskManager != null) {
            maskManager.shutdown();
        }

        lastMoveRefreshTick.clear();
        getLogger().info("Mirage disabled.");
    }

    private MaskManager createMaskManager() {
        return new MaskManager(
                this,
                hiddenMaterials,
                hiddenEntities,
                enabledWorlds,
                revealDistance,
                searchRadius,
                requireSolidMask,
                rescanRadiusChunks,
                debug
        );
    }

    private void startRescanTask() {
        if (rescanTask != null) {
            rescanTask.cancel();
        }

        long period = Math.max(20L, rescanIntervalTicks);
        rescanTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!maskManager.isWorldEnabled(player.getWorld())) {
                    continue;
                }

                maskManager.refreshNearby(player);
                maskManager.refreshNearbyEntities(player);
            }
        }, period, period);
    }

    private void loadLocalConfig() {
        reloadConfig();
        FileConfiguration cfg = getConfig();

        revealDistance = cfg.getDouble("settings.reveal-distance", 10.0);
        searchRadius = cfg.getInt("settings.search-radius", 6);
        requireSolidMask = cfg.getBoolean("settings.require-solid-mask", true);
        rescanRadiusChunks = cfg.getInt("settings.rescan-radius-chunks", 2);
        rescanIntervalTicks = cfg.getInt("settings.rescan-interval-ticks", 40);
        debug = cfg.getBoolean("settings.debug", false);

        hiddenMaterials = new HashSet<>();
        for (String entry : cfg.getStringList("hidden-materials")) {
            Material material = Material.matchMaterial(entry);
            if (material == null) {
                getLogger().warning("Unknown hidden material in config: " + entry);
                continue;
            }
            hiddenMaterials.add(material);
        }
        addMatchingMaterials(cfg.getStringList("hidden-material-patterns"));

        hiddenEntities = new HashSet<>();
        for (String entry : cfg.getStringList("hidden-entities")) {
            try {
                hiddenEntities.add(EntityType.valueOf(entry.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                getLogger().warning("Unknown hidden entity in config: " + entry);
            }
        }
        addMatchingEntities(cfg.getStringList("hidden-entity-patterns"));

        enabledWorlds = new HashSet<>(cfg.getStringList("worlds.enabled"));
    }

    private void addMatchingMaterials(List<String> patterns) {
        for (String pattern : patterns) {
            String normalizedPattern = pattern.trim().toUpperCase(Locale.ROOT);
            int matches = 0;

            for (Material material : Material.values()) {
                if (material.isBlock() && matchesGlob(material.name(), normalizedPattern)) {
                    hiddenMaterials.add(material);
                    matches++;
                }
            }

            if (matches == 0) {
                getLogger().warning("Hidden material pattern matched no blocks: " + pattern);
            }
        }
    }

    private void addMatchingEntities(List<String> patterns) {
        for (String pattern : patterns) {
            String normalizedPattern = pattern.trim().toUpperCase(Locale.ROOT);
            int matches = 0;

            for (EntityType entityType : EntityType.values()) {
                if (matchesGlob(entityType.name(), normalizedPattern)) {
                    hiddenEntities.add(entityType);
                    matches++;
                }
            }

            if (matches == 0) {
                getLogger().warning("Hidden entity pattern matched no entity types: " + pattern);
            }
        }
    }

    private boolean matchesGlob(String value, String pattern) {
        int valueIndex = 0;
        int patternIndex = 0;
        int wildcardIndex = -1;
        int wildcardMatchIndex = 0;

        while (valueIndex < value.length()) {
            if (patternIndex < pattern.length() && pattern.charAt(patternIndex) == value.charAt(valueIndex)) {
                valueIndex++;
                patternIndex++;
            } else if (patternIndex < pattern.length() && pattern.charAt(patternIndex) == '*') {
                wildcardIndex = patternIndex++;
                wildcardMatchIndex = valueIndex;
            } else if (wildcardIndex >= 0) {
                patternIndex = wildcardIndex + 1;
                valueIndex = ++wildcardMatchIndex;
            } else {
                return false;
            }
        }

        while (patternIndex < pattern.length() && pattern.charAt(patternIndex) == '*') {
            patternIndex++;
        }
        return patternIndex == pattern.length();
    }

    public void reloadPlugin() {
        loadLocalConfig();

        if (maskManager != null) {
            maskManager.shutdown();
        }

        this.maskManager = createMaskManager();
        startRescanTask();
        lastMoveRefreshTick.clear();

        Bukkit.getScheduler().runTask(this, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (maskManager.isWorldEnabled(player.getWorld())) {
                    maskManager.bootstrapPlayer(player);
                }
            }
        });
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase(COMMAND_NAME)) {
            return false;
        }

        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            sender.sendMessage("§cYou do not have permission.");
            return true;
        }

        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadPlugin();
            sender.sendMessage("§aMirage reloaded.");
            return true;
        }

        if (args.length == 1 && args[0].equalsIgnoreCase("stats")) {
            sendStats(sender);
            return true;
        }

        if (args.length == 2 && args[0].equalsIgnoreCase("stats") && args[1].equalsIgnoreCase("reset")) {
            maskManager.resetStats();
            sender.sendMessage("§aMirage stats reset.");
            return true;
        }

        sender.sendMessage("§eUsage: /mirage reload");
        sender.sendMessage("§eUsage: /mirage stats");
        sender.sendMessage("§eUsage: /mirage stats reset");
        return true;
    }

    private void sendStats(CommandSender sender) {
    sender.sendMessage("§8§m----------------------------");
    sender.sendMessage("§bMirage");
    sender.sendMessage("§7Uptime: §f" + MaskManager.formatDuration(maskManager.getUptimeMillis()));
    sender.sendMessage("§7Online players: §f" + Bukkit.getOnlinePlayers().size());
    sender.sendMessage("§7Tracked players: §f" + maskManager.getTrackedPlayerCount());
    sender.sendMessage("§7Cached chunks: §f" + maskManager.getTrackedChunkCacheCount());
    sender.sendMessage("§7Tracked hidden blocks: §f" + maskManager.getTrackedHiddenBlockCount());
    sender.sendMessage("§7Currently masked blocks: §f" + maskManager.getMaskedBlockCount());
    sender.sendMessage("§7Currently hidden entities: §f" + maskManager.getHiddenEntityCount());
    sender.sendMessage("§7Mask cache size: §f" + maskManager.getMaskCacheSize());
    sender.sendMessage("§7Move events seen: §f" + maskManager.getMoveEventsSeen());
    sender.sendMessage("§7Move refreshes performed: §f" + maskManager.getMoveRefreshesPerformed());
    sender.sendMessage("§8§m----------------------------");

    sender.sendMessage("§bChunk scans§7: count=§f" + maskManager.getChunkScans()
            + " §7avg=§f" + MaskManager.formatMs(maskManager.getChunkScanAvgMs()) + "ms"
            + " §7max=§f" + MaskManager.formatMs(maskManager.getChunkScanMaxMs()) + "ms");

    sender.sendMessage("§bChunk sends§7: count=§f" + maskManager.getChunkSendCalls()
            + " §7avg=§f" + MaskManager.formatMs(maskManager.getChunkSendAvgMs()) + "ms"
            + " §7max=§f" + MaskManager.formatMs(maskManager.getChunkSendMaxMs()) + "ms");

    sender.sendMessage("§bBlock refreshes§7: count=§f" + maskManager.getNearbyRefreshCalls()
            + " §7avg=§f" + MaskManager.formatMs(maskManager.getNearbyRefreshAvgMs()) + "ms"
            + " §7max=§f" + MaskManager.formatMs(maskManager.getNearbyRefreshMaxMs()) + "ms");

    sender.sendMessage("§bEntity refreshes§7: count=§f" + maskManager.getEntityRefreshCalls()
            + " §7avg=§f" + MaskManager.formatMs(maskManager.getEntityRefreshAvgMs()) + "ms"
            + " §7max=§f" + MaskManager.formatMs(maskManager.getEntityRefreshMaxMs()) + "ms");

    sender.sendMessage("§bSingle block updates§7: count=§f" + maskManager.getSingleBlockUpdateCalls()
            + " §7avg=§f" + MaskManager.formatMs(maskManager.getSingleBlockUpdateAvgMs()) + "ms"
            + " §7max=§f" + MaskManager.formatMs(maskManager.getSingleBlockUpdateMaxMs()) + "ms");

    sender.sendMessage("§bMask builds§7: count=§f" + maskManager.getGetOrCreateMaskCalls()
            + " §7avg=§f" + MaskManager.formatMs(maskManager.getGetOrCreateMaskAvgMs()) + "ms"
            + " §7max=§f" + MaskManager.formatMs(maskManager.getGetOrCreateMaskMaxMs()) + "ms");

    sender.sendMessage("§bMask search§7: count=§f" + maskManager.getFindBestMaskCalls()
            + " §7avg=§f" + MaskManager.formatMs(maskManager.getFindBestMaskAvgMs()) + "ms"
            + " §7max=§f" + MaskManager.formatMs(maskManager.getFindBestMaskMaxMs()) + "ms");

    sender.sendMessage("§bMask BFS§7: count=§f" + maskManager.getBfsCalls()
            + " §7avg=§f" + MaskManager.formatMs(maskManager.getBfsAvgMs()) + "ms"
            + " §7max=§f" + MaskManager.formatMs(maskManager.getBfsMaxMs()) + "ms");

    sender.sendMessage("§8§m----------------------------");
}


    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (maskManager.isWorldEnabled(event.getPlayer().getWorld())) {
                maskManager.bootstrapPlayer(event.getPlayer());
            }
        }, 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        maskManager.removePlayer(event.getPlayer());
        lastMoveRefreshTick.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        // Paper keeps plugin-managed entity visibility until it is explicitly restored.
        maskManager.removePlayer(event.getPlayer());
        lastMoveRefreshTick.remove(event.getPlayer().getUniqueId());

        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (maskManager.isWorldEnabled(event.getPlayer().getWorld())) {
                maskManager.bootstrapPlayer(event.getPlayer());
            }
        }, 5L);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Bukkit.getScheduler().runTask(this, () -> {
            Player player = event.getPlayer();
            maskManager.removePlayer(player);
            lastMoveRefreshTick.remove(player.getUniqueId());
            if (maskManager.isWorldEnabled(player.getWorld())) {
                maskManager.bootstrapPlayer(player);
            }
        });
    }

    @EventHandler
    public void onChunkLoad(PlayerChunkLoadEvent event) {
        if (!maskManager.isWorldEnabled(event.getPlayer().getWorld())) {
            return;
        }
        maskManager.handleChunkSent(event.getPlayer(), event.getChunk());
    }

    @EventHandler
    public void onChunkUnload(PlayerChunkUnloadEvent event) {
        maskManager.handleChunkUnsent(event.getPlayer(), event.getChunk());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null) {
            return;
        }

        Player player = event.getPlayer();
        maskManager.incrementMoveEventsSeen();

        if (!maskManager.isWorldEnabled(player.getWorld())) {
            return;
        }

        if (from.getBlockX() == to.getBlockX()
                && from.getBlockY() == to.getBlockY()
                && from.getBlockZ() == to.getBlockZ()) {
            return;
        }

        long now = player.getWorld().getFullTime();
        long last = lastMoveRefreshTick.getOrDefault(player.getUniqueId(), Long.MIN_VALUE);

        boolean chunkChanged = (from.getBlockX() >> 4) != (to.getBlockX() >> 4)
                || (from.getBlockZ() >> 4) != (to.getBlockZ() >> 4);

        boolean shouldDistanceRefresh = maskManager.shouldDoDistanceRefresh(player, MOVE_REFRESH_DISTANCE_THRESHOLD);

        if (!chunkChanged && !shouldDistanceRefresh) {
            return;
        }

        if (!chunkChanged && (now - last) < MOVE_REFRESH_COOLDOWN_TICKS) {
            return;
        }

        lastMoveRefreshTick.put(player.getUniqueId(), now);
        maskManager.refreshNearby(player);
        maskManager.incrementMoveRefreshesPerformed();

        if (chunkChanged) {
            maskManager.refreshNearbyEntities(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (!maskManager.isWorldEnabled(block.getWorld())) {
            return;
        }

        maskManager.invalidateNearbyMasks(block);
        maskManager.handleBlockPlaced(block);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMultiPlace(BlockMultiPlaceEvent event) {
        event.getReplacedBlockStates().forEach(state -> {
            Block block = state.getLocation().getBlock();
            if (!maskManager.isWorldEnabled(block.getWorld())) {
                return;
            }

            maskManager.invalidateNearbyMasks(block);
            maskManager.handleBlockPlaced(block);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (!maskManager.isWorldEnabled(block.getWorld())) {
            return;
        }

        maskManager.invalidateNearbyMasks(block);
        maskManager.handleBlockBroken(block);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityAdd(EntityAddToWorldEvent event) {
        if (!maskManager.isWorldEnabled(event.getEntity().getWorld())) {
            return;
        }

        maskManager.refreshPlayersNearEntity(event.getEntity(), 48.0);
    }
}
