package io.github.hmmcrs.mirage;

import io.papermc.paper.math.Position;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class MaskManager {

    private final MiragePlugin plugin;
    private final Set<Material> hiddenMaterials;
    private final Set<EntityType> hiddenEntities;
    private final Set<String> enabledWorlds;
    private final double revealDistanceSquared;
    private final int searchRadius;
    private final boolean requireSolidMask;
    private final int rescanRadiusChunks;
    private final boolean debug;

    private final Map<UUID, Map<Long, Set<BlockPos>>> hiddenByChunkCache = new HashMap<>();
    private final Map<UUID, Set<BlockPos>> currentlyMaskedByPlayer = new HashMap<>();
    // Resent on the next refresh after a nearby block changes the selected mask.
    private final Map<UUID, Set<BlockPos>> dirtyMaskedByPlayer = new HashMap<>();
    private final Map<UUID, Set<UUID>> currentlyHiddenEntitiesByPlayer = new HashMap<>();
    private final Map<UUID, Set<Long>> loadedChunksByPlayer = new HashMap<>();
    private final Map<UUID, BlockPos> lastRefreshCenterByPlayer = new HashMap<>();
    private final Map<BlockPos, BlockData> maskCache = new HashMap<>();
    private long moveEventsSeen;
    private long moveRefreshesPerformed;
    private long chunkScans;
    private long chunkScanNanosTotal;
    private long chunkScanNanosMax;
    private long chunkSendCalls;
    private long chunkSendNanosTotal;
    private long chunkSendNanosMax;
    private long nearbyRefreshCalls;
    private long nearbyRefreshNanosTotal;
    private long nearbyRefreshNanosMax;
    private long entityRefreshCalls;
    private long entityRefreshNanosTotal;
    private long entityRefreshNanosMax;
    private long singleBlockUpdateCalls;
    private long singleBlockUpdateNanosTotal;
    private long singleBlockUpdateNanosMax;
    private long getOrCreateMaskCalls;
    private long getOrCreateMaskNanosTotal;
    private long getOrCreateMaskNanosMax;
    private long findBestMaskCalls;
    private long findBestMaskNanosTotal;
    private long findBestMaskNanosMax;
    private long bfsCalls;
    private long bfsNanosTotal;
    private long bfsNanosMax;
    private final long createdAtMillis = System.currentTimeMillis();

    public MaskManager(
            MiragePlugin plugin,
            Set<Material> hiddenMaterials,
            Set<EntityType> hiddenEntities,
            Set<String> enabledWorlds,
            double revealDistance,
            int searchRadius,
            boolean requireSolidMask,
            int rescanRadiusChunks,
            boolean debug
    ) {
        this.plugin = plugin;
        this.hiddenMaterials = new HashSet<>(hiddenMaterials);
        this.hiddenEntities = new HashSet<>(hiddenEntities);
        this.enabledWorlds = new HashSet<>(enabledWorlds);
        this.revealDistanceSquared = revealDistance * revealDistance;
        this.searchRadius = Math.max(1, searchRadius);
        this.requireSolidMask = requireSolidMask;
        this.rescanRadiusChunks = Math.max(0, rescanRadiusChunks);
        this.debug = debug;
    }

    public boolean isWorldEnabled(World world) {
        return enabledWorlds.isEmpty() || enabledWorlds.contains(world.getName());
    }

    public void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            unmaskAll(player);
            revealAllEntities(player);
        }

        hiddenByChunkCache.clear();
        currentlyMaskedByPlayer.clear();
        dirtyMaskedByPlayer.clear();
        currentlyHiddenEntitiesByPlayer.clear();
        loadedChunksByPlayer.clear();
        lastRefreshCenterByPlayer.clear();
        maskCache.clear();
    }

    public void bootstrapPlayer(Player player) {
        removePlayer(player);

        if (!isWorldEnabled(player.getWorld())) {
            return;
        }

        Chunk center = player.getLocation().getChunk();
        World world = player.getWorld();

        for (int dx = -rescanRadiusChunks; dx <= rescanRadiusChunks; dx++) {
            for (int dz = -rescanRadiusChunks; dz <= rescanRadiusChunks; dz++) {
                int cx = center.getX() + dx;
                int cz = center.getZ() + dz;
                if (world.isChunkLoaded(cx, cz)) {
                    handleChunkSent(player, world.getChunkAt(cx, cz));
                }
            }
        }

        refreshNearbyEntities(player);
        lastRefreshCenterByPlayer.put(
                player.getUniqueId(),
                BlockPos.of(world, player.getLocation().getBlockX(), player.getLocation().getBlockY(), player.getLocation().getBlockZ())
        );
    }

    public void removePlayer(Player player) {
        unmaskAll(player);
        revealAllEntities(player);
        currentlyMaskedByPlayer.remove(player.getUniqueId());
        dirtyMaskedByPlayer.remove(player.getUniqueId());
        currentlyHiddenEntitiesByPlayer.remove(player.getUniqueId());
        loadedChunksByPlayer.remove(player.getUniqueId());
        lastRefreshCenterByPlayer.remove(player.getUniqueId());
    }

    public void handleChunkSent(Player player, Chunk chunk) {
        long start = System.nanoTime();
        try {
            if (!isWorldEnabled(chunk.getWorld())) {
                return;
            }

            Set<Long> loadedChunkKeys = loadedChunksByPlayer.computeIfAbsent(player.getUniqueId(), k -> new HashSet<>());
            long key = BlockPos.chunkKey(chunk.getX(), chunk.getZ());
            loadedChunkKeys.add(key);

            Set<BlockPos> hiddenPositions = getOrScanHiddenPositions(chunk);
            if (hiddenPositions.isEmpty()) {
                refreshChunkEntities(player, chunk);
                return;
            }

            Map<BlockPos, BlockData> blockChanges = new HashMap<>();
            Set<BlockPos> maskedPositions = currentlyMaskedByPlayer.computeIfAbsent(player.getUniqueId(), k -> new HashSet<>());

            for (BlockPos pos : hiddenPositions) {
                if (shouldMaskBlock(player, pos)) {
                    blockChanges.put(pos, getOrCreateMask(chunk.getWorld(), pos));
                    maskedPositions.add(pos);
                } else {
                    maskedPositions.remove(pos);
                }
            }

            if (!blockChanges.isEmpty()) {
                player.sendMultiBlockChange(toBlockChangeMap(blockChanges));
            }

            refreshChunkEntities(player, chunk);
        } finally {
            recordChunkSend(System.nanoTime() - start);
        }
    }

    public void handleChunkUnsent(Player player, Chunk chunk) {
        long key = BlockPos.chunkKey(chunk.getX(), chunk.getZ());

        Set<Long> loadedChunkKeys = loadedChunksByPlayer.get(player.getUniqueId());
        if (loadedChunkKeys != null) {
            loadedChunkKeys.remove(key);
        }

        Set<BlockPos> hiddenPositions = getCachedHiddenPositions(chunk.getWorld(), key);
        if (hiddenPositions != null && !hiddenPositions.isEmpty()) {
            Set<BlockPos> maskedPositions = currentlyMaskedByPlayer.get(player.getUniqueId());
            if (maskedPositions != null) {
                maskedPositions.removeAll(hiddenPositions);
            }
        }

        for (Entity entity : chunk.getEntities()) {
            showEntityIfTracked(player, entity);
        }

        evictChunkIfUntracked(chunk.getWorld(), key);
    }

    public void handleBlockPlaced(Block block) {
        long start = System.nanoTime();
        try {
            updateChunkCacheForBlock(block);
            updatePlayersForSingleBlock(block);
        } finally {
            recordSingleBlockUpdate(System.nanoTime() - start);
        }
    }

    public void handleBlockBroken(Block block) {
        long start = System.nanoTime();
        try {
            updateChunkCacheForBlock(block);
            updatePlayersForSingleBlock(block);
        } finally {
            recordSingleBlockUpdate(System.nanoTime() - start);
        }
    }

    public void invalidateNearbyMasks(Block block) {
        World world = block.getWorld();
        Set<BlockPos> invalidated = new HashSet<>();
        maskCache.keySet().removeIf(pos -> {
            boolean affected = pos.worldId().equals(world.getUID())
                    && Math.abs(pos.x() - block.getX())
                    + Math.abs(pos.y() - block.getY())
                    + Math.abs(pos.z() - block.getZ()) <= searchRadius;
            if (affected) {
                invalidated.add(pos);
            }
            return affected;
        });

        if (invalidated.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, Set<BlockPos>> entry : currentlyMaskedByPlayer.entrySet()) {
            Set<BlockPos> affectedForPlayer = new HashSet<>(entry.getValue());
            affectedForPlayer.retainAll(invalidated);
            if (!affectedForPlayer.isEmpty()) {
                dirtyMaskedByPlayer
                        .computeIfAbsent(entry.getKey(), ignored -> new HashSet<>())
                        .addAll(affectedForPlayer);
            }
        }
    }

    public void refreshNearby(Player player) {
        long start = System.nanoTime();
        try {
            if (!isWorldEnabled(player.getWorld())) {
                return;
            }

            Set<Long> loadedChunkKeys = loadedChunksByPlayer.get(player.getUniqueId());
            if (loadedChunkKeys == null || loadedChunkKeys.isEmpty()) {
                return;
            }

            World world = player.getWorld();
            Set<BlockPos> maskedPositions = currentlyMaskedByPlayer.computeIfAbsent(player.getUniqueId(), k -> new HashSet<>());
            Set<BlockPos> dirtyPositions = dirtyMaskedByPlayer.computeIfAbsent(player.getUniqueId(), k -> new HashSet<>());
            Map<BlockPos, BlockData> blockChanges = new HashMap<>();
            List<BlockPos> toReveal = new ArrayList<>();

            for (long key : loadedChunkKeys) {
                Set<BlockPos> hiddenPositions = getCachedHiddenPositions(world, key);
                if (hiddenPositions == null || hiddenPositions.isEmpty()) {
                    continue;
                }

                for (BlockPos pos : hiddenPositions) {
                    boolean shouldMask = shouldMaskBlock(player, pos);
                    boolean isMasked = maskedPositions.contains(pos);

                    if (shouldMask && (!isMasked || dirtyPositions.remove(pos))) {
                        blockChanges.put(pos, getOrCreateMask(world, pos));
                        maskedPositions.add(pos);
                    } else if (isMasked) {
                        toReveal.add(pos);
                        maskedPositions.remove(pos);
                        dirtyPositions.remove(pos);
                    }
                }
            }

            if (!blockChanges.isEmpty()) {
                player.sendMultiBlockChange(toBlockChangeMap(blockChanges));
            }

            for (BlockPos pos : toReveal) {
                revealRealBlock(player, pos);
            }
        } finally {
            recordNearbyRefresh(System.nanoTime() - start);
        }
    }

    public void refreshPlayersNear(Location location, double radius) {
        World world = location.getWorld();
        if (world == null) {
            return;
        }

        double radiusSquared = radius * radius;
        for (Player player : world.getPlayers()) {
            if (!isWorldEnabled(player.getWorld())) {
                continue;
            }
            if (player.getLocation().distanceSquared(location) <= radiusSquared) {
                refreshNearby(player);
            }
        }
    }

    public void refreshNearbyEntities(Player player) {
        long start = System.nanoTime();
        try {
            World world = player.getWorld();
            int playerChunkX = player.getLocation().getBlockX() >> 4;
            int playerChunkZ = player.getLocation().getBlockZ() >> 4;

            for (int dx = -rescanRadiusChunks; dx <= rescanRadiusChunks; dx++) {
                for (int dz = -rescanRadiusChunks; dz <= rescanRadiusChunks; dz++) {
                    int cx = playerChunkX + dx;
                    int cz = playerChunkZ + dz;
                    if (!world.isChunkLoaded(cx, cz)) {
                        continue;
                    }
                    refreshChunkEntities(player, world.getChunkAt(cx, cz));
                }
            }
        } finally {
            recordEntityRefresh(System.nanoTime() - start);
        }
    }

    public void refreshPlayersNearEntity(Entity entity, double radius) {
        double radiusSquared = radius * radius;
        for (Player player : entity.getWorld().getPlayers()) {
            if (!isWorldEnabled(player.getWorld())) {
                continue;
            }
            if (player.getLocation().distanceSquared(entity.getLocation()) <= radiusSquared) {
                refreshEntity(player, entity);
            }
        }
    }

    public boolean shouldDoDistanceRefresh(Player player, int movedBlocksThreshold) {
        BlockPos previous = lastRefreshCenterByPlayer.get(player.getUniqueId());
        BlockPos now = BlockPos.of(
                player.getWorld(),
                player.getLocation().getBlockX(),
                player.getLocation().getBlockY(),
                player.getLocation().getBlockZ()
        );

        lastRefreshCenterByPlayer.put(player.getUniqueId(), now);

        if (previous == null) {
            return true;
        }

        if ((previous.x() >> 4) != (now.x() >> 4) || (previous.z() >> 4) != (now.z() >> 4)) {
            return true;
        }

        int dx = Math.abs(previous.x() - now.x());
        int dy = Math.abs(previous.y() - now.y());
        int dz = Math.abs(previous.z() - now.z());
        return (dx + dy + dz) >= movedBlocksThreshold;
    }

    private void updatePlayersForSingleBlock(Block block) {
        World world = block.getWorld();
        BlockPos pos = BlockPos.of(world, block.getX(), block.getY(), block.getZ());
        long chunkKey = pos.chunkKey();

        for (Player player : world.getPlayers()) {
            if (!isWorldEnabled(player.getWorld())) {
                continue;
            }

            Set<Long> loaded = loadedChunksByPlayer.get(player.getUniqueId());
            if (loaded == null || !loaded.contains(chunkKey)) {
                continue;
            }

            refreshOne(player, pos);
        }
    }

    private void updateChunkCacheForBlock(Block block) {
        World world = block.getWorld();
        UUID worldId = world.getUID();
        long key = BlockPos.chunkKey(block.getX() >> 4, block.getZ() >> 4);
        BlockPos pos = BlockPos.of(world, block.getX(), block.getY(), block.getZ());

        Map<Long, Set<BlockPos>> byChunk = hiddenByChunkCache.get(worldId);
        if (byChunk == null) {
            return;
        }
        Set<BlockPos> set = byChunk.get(key);
        if (set == null) {
            return;
        }

        boolean shouldTrack = hiddenMaterials.contains(block.getType()) && block.getY() < 0;
        if (shouldTrack) {
            set.add(pos);
        } else {
            set.remove(pos);
            if (set.isEmpty()) {
                byChunk.remove(key);
            }
        }

        maskCache.remove(pos);
    }

    private void refreshOne(Player player, BlockPos pos) {
        World world = player.getWorld();
        if (!world.getUID().equals(pos.worldId())) {
            return;
        }

        Block realBlock = world.getBlockAt(pos.x(), pos.y(), pos.z());
        Set<BlockPos> maskedSet = currentlyMaskedByPlayer.computeIfAbsent(player.getUniqueId(), k -> new HashSet<>());

        if (!hiddenMaterials.contains(realBlock.getType()) || pos.y() >= 0) {
            if (maskedSet.contains(pos)) {
                revealRealBlock(player, pos);
            }
            return;
        }

        boolean shouldMask = shouldMaskBlock(player, pos);
        boolean isMasked = maskedSet.contains(pos);

        if (shouldMask) {
            player.sendBlockChange(pos.toLocation(world), getOrCreateMask(world, pos));
            maskedSet.add(pos);
        } else if (isMasked) {
            revealRealBlock(player, pos);
        }
    }

    private boolean shouldMaskBlock(Player player, BlockPos pos) {
        if (pos.y() >= 0) {
            return false;
        }

        Location playerLocation = player.getLocation();
        if (playerLocation.getY() > 0) {
            return true;
        }

        return pos.distanceSquared(playerLocation) > revealDistanceSquared;
    }

    private boolean shouldHideEntity(Player player, Entity entity) {
        if (!hiddenEntities.contains(entity.getType())) {
            return false;
        }
        if (entity.getLocation().getY() >= 0) {
            return false;
        }

        Location playerLocation = player.getLocation();
        if (playerLocation.getY() > 0) {
            return true;
        }

        return entity.getLocation().distanceSquared(playerLocation) > revealDistanceSquared;
    }

    private void refreshChunkEntities(Player player, Chunk chunk) {
        for (Entity entity : chunk.getEntities()) {
            refreshEntity(player, entity);
        }
    }

    private void refreshEntity(Player player, Entity entity) {
        if (!entity.isValid()) {
            showEntityIfTracked(player, entity);
            return;
        }

        if (entity instanceof Player) {
            return;
        }

        Set<UUID> hiddenSet = currentlyHiddenEntitiesByPlayer.computeIfAbsent(player.getUniqueId(), k -> new HashSet<>());
        boolean trackedHidden = hiddenSet.contains(entity.getUniqueId());

        if (shouldHideEntity(player, entity)) {
            player.hideEntity(plugin, entity);
            hiddenSet.add(entity.getUniqueId());
        } else if (trackedHidden) {
            player.showEntity(plugin, entity);
            hiddenSet.remove(entity.getUniqueId());
        }
    }

    private void showEntityIfTracked(Player player, Entity entity) {
        Set<UUID> hiddenSet = currentlyHiddenEntitiesByPlayer.get(player.getUniqueId());
        if (hiddenSet != null && hiddenSet.remove(entity.getUniqueId())) {
            try {
                player.showEntity(plugin, entity);
            } catch (IllegalArgumentException ex) {
                if (debug) {
                    plugin.getLogger().fine("Could not restore entity visibility for " + entity.getUniqueId() + ": " + ex.getMessage());
                }
            }
        }
    }

    private void revealRealBlock(Player player, BlockPos pos) {
        World world = player.getWorld();
        if (!world.getUID().equals(pos.worldId())) {
            return;
        }

        Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
        player.sendBlockChange(pos.toLocation(world), block.getBlockData());

        Set<BlockPos> masked = currentlyMaskedByPlayer.get(player.getUniqueId());
        if (masked != null) {
            masked.remove(pos);
        }
    }

    private void unmaskAll(Player player) {
        Set<BlockPos> masked = currentlyMaskedByPlayer.get(player.getUniqueId());
        if (masked == null || masked.isEmpty()) {
            return;
        }

        World world = player.getWorld();
        for (BlockPos pos : new HashSet<>(masked)) {
            if (world.getUID().equals(pos.worldId())) {
                Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
                player.sendBlockChange(pos.toLocation(world), block.getBlockData());
            }
        }
        masked.clear();
    }

    private void revealAllEntities(Player player) {
        Set<UUID> hiddenSet = currentlyHiddenEntitiesByPlayer.get(player.getUniqueId());
        if (hiddenSet == null || hiddenSet.isEmpty()) {
            return;
        }

        for (UUID uuid : new HashSet<>(hiddenSet)) {
            Entity entity = Bukkit.getEntity(uuid);
            if (entity != null) {
                try {
                    player.showEntity(plugin, entity);
                } catch (IllegalArgumentException ex) {
                    if (debug) {
                        plugin.getLogger().fine("Could not restore entity visibility for " + uuid + ": " + ex.getMessage());
                    }
                }
            }
        }
        hiddenSet.clear();
    }

    private void evictChunkIfUntracked(World world, long key) {
        UUID worldId = world.getUID();
        for (Map.Entry<UUID, Set<Long>> entry : loadedChunksByPlayer.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.getWorld().getUID().equals(worldId) && entry.getValue().contains(key)) {
                return;
            }
        }

        Map<Long, Set<BlockPos>> byChunk = hiddenByChunkCache.get(worldId);
        if (byChunk != null) {
            byChunk.remove(key);
            if (byChunk.isEmpty()) {
                hiddenByChunkCache.remove(worldId);
            }
        }
        maskCache.keySet().removeIf(pos -> pos.worldId().equals(worldId) && pos.chunkKey() == key);
    }

    private Set<BlockPos> getOrScanHiddenPositions(Chunk chunk) {
        UUID worldId = chunk.getWorld().getUID();
        long key = BlockPos.chunkKey(chunk.getX(), chunk.getZ());

        Map<Long, Set<BlockPos>> byChunk = hiddenByChunkCache.computeIfAbsent(worldId, k -> new HashMap<>());
        Set<BlockPos> cached = byChunk.get(key);
        if (cached != null) {
            return cached;
        }

        Set<BlockPos> found = new HashSet<>();
        scanChunkForHidden(chunk, found);
        byChunk.put(key, found);
        return found;
    }

    private Set<BlockPos> getCachedHiddenPositions(World world, long key) {
        Map<Long, Set<BlockPos>> byChunk = hiddenByChunkCache.get(world.getUID());
        if (byChunk == null) {
            return null;
        }
        return byChunk.get(key);
    }

    private void scanChunkForHidden(Chunk chunk, Set<BlockPos> out) {
        long start = System.nanoTime();
        try {
            World world = chunk.getWorld();
            int minY = world.getMinHeight();
            int maxY = Math.min(-1, world.getMaxHeight() - 1);

            if (minY > maxY) {
                return;
            }

            int baseX = chunk.getX() << 4;
            int baseZ = chunk.getZ() << 4;

            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = minY; y <= maxY; y++) {
                        Block block = world.getBlockAt(baseX + x, y, baseZ + z);
                        if (hiddenMaterials.contains(block.getType())) {
                            out.add(BlockPos.of(world, block.getX(), block.getY(), block.getZ()));
                        }
                    }
                }
            }
        } finally {
            recordChunkScan(System.nanoTime() - start);
        }
    }

    private BlockData getOrCreateMask(World world, BlockPos pos) {
        long start = System.nanoTime();
        try {
            BlockData cached = maskCache.get(pos);
            if (cached != null && isAllowedMask(cached.getMaterial())) {
                return cached.clone();
            }

            BlockData mask = findBestMask(world, pos);
            if (mask != null) {
                maskCache.put(pos, mask.clone());
                return mask;
            }

            BlockData fallback = fallbackMask(world, pos);
            maskCache.put(pos, fallback.clone());
            return fallback;
        } finally {
            recordGetOrCreateMask(System.nanoTime() - start);
        }
    }

    private BlockData findBestMask(World world, BlockPos pos) {
        long start = System.nanoTime();
        try {
            Block up = world.getBlockAt(pos.x(), pos.y() + 1, pos.z());
            if (isAllowedMaskBlock(up)) {
                return up.getBlockData().clone();
            }

            Block down = world.getBlockAt(pos.x(), pos.y() - 1, pos.z());
            if (isAllowedMaskBlock(down)) {
                return down.getBlockData().clone();
            }

            Block east = world.getBlockAt(pos.x() + 1, pos.y(), pos.z());
            if (isAllowedMaskBlock(east)) {
                return east.getBlockData().clone();
            }

            Block west = world.getBlockAt(pos.x() - 1, pos.y(), pos.z());
            if (isAllowedMaskBlock(west)) {
                return west.getBlockData().clone();
            }

            Block south = world.getBlockAt(pos.x(), pos.y(), pos.z() + 1);
            if (isAllowedMaskBlock(south)) {
                return south.getBlockData().clone();
            }

            Block north = world.getBlockAt(pos.x(), pos.y(), pos.z() - 1);
            if (isAllowedMaskBlock(north)) {
                return north.getBlockData().clone();
            }

            return bfsNearestAllowed(world, pos);
        } finally {
            recordFindBestMask(System.nanoTime() - start);
        }
    }

    private BlockData bfsNearestAllowed(World world, BlockPos start) {
        long timer = System.nanoTime();
        try {
            Set<BlockPos> visited = new HashSet<>();
            ArrayDeque<BlockPos> queue = new ArrayDeque<>();

            queue.add(start);
            visited.add(start);

            while (!queue.isEmpty()) {
                BlockPos current = queue.poll();

                int manhattan = Math.abs(current.x() - start.x())
                        + Math.abs(current.y() - start.y())
                        + Math.abs(current.z() - start.z());
                if (manhattan > searchRadius) {
                    continue;
                }

                if (!current.equals(start)) {
                    Block block = world.getBlockAt(current.x(), current.y(), current.z());
                    if (isAllowedMaskBlock(block)) {
                        return block.getBlockData().clone();
                    }
                }

                tryAdd(world, start, current.x() + 1, current.y(), current.z(), visited, queue);
                tryAdd(world, start, current.x() - 1, current.y(), current.z(), visited, queue);
                tryAdd(world, start, current.x(), current.y() + 1, current.z(), visited, queue);
                tryAdd(world, start, current.x(), current.y() - 1, current.z(), visited, queue);
                tryAdd(world, start, current.x(), current.y(), current.z() + 1, visited, queue);
                tryAdd(world, start, current.x(), current.y(), current.z() - 1, visited, queue);
            }

            return null;
        } finally {
            recordBfs(System.nanoTime() - timer);
        }
    }

    private void tryAdd(World world, BlockPos start, int x, int y, int z, Set<BlockPos> visited, ArrayDeque<BlockPos> queue) {
        int manhattan = Math.abs(x - start.x()) + Math.abs(y - start.y()) + Math.abs(z - start.z());
        if (manhattan > searchRadius) {
            return;
        }

        if (y < world.getMinHeight() || y > world.getMaxHeight() - 1) {
            return;
        }

        BlockPos next = BlockPos.of(world, x, y, z);
        if (visited.add(next)) {
            queue.add(next);
        }
    }

    private BlockData fallbackMask(World world, BlockPos pos) {
        if (pos.y() <= -32 && Material.DEEPSLATE.isBlock()) {
            return Material.DEEPSLATE.createBlockData();
        }
        return Material.STONE.createBlockData();
    }

    private boolean isAllowedMaskBlock(Block block) {
        return isAllowedMask(block.getType());
    }

    private boolean isAllowedMask(Material material) {
        if (material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR) {
            return false;
        }
        if (material == Material.WATER || material == Material.LAVA) {
            return false;
        }
        if (material == Material.BARRIER || material == Material.LIGHT || material == Material.STRUCTURE_VOID) {
            return false;
        }
        if (hiddenMaterials.contains(material)) {
            return false;
        }
        return !requireSolidMask || material.isSolid();
    }

    private Map<Position, BlockData> toBlockChangeMap(Map<BlockPos, BlockData> blockChanges) {
        Map<Position, BlockData> positions = new HashMap<>();
        for (Map.Entry<BlockPos, BlockData> entry : blockChanges.entrySet()) {
            BlockPos pos = entry.getKey();
            positions.put(Position.block(pos.x(), pos.y(), pos.z()), entry.getValue());
        }
        return positions;
    }

    public void incrementMoveEventsSeen() {
        moveEventsSeen++;
    }

    public void incrementMoveRefreshesPerformed() {
        moveRefreshesPerformed++;
    }

    public long getMoveEventsSeen() {
        return moveEventsSeen;
    }

    public long getMoveRefreshesPerformed() {
        return moveRefreshesPerformed;
    }

    public int getTrackedChunkCacheCount() {
        int total = 0;
        for (Map<Long, Set<BlockPos>> byChunk : hiddenByChunkCache.values()) {
            total += byChunk.size();
        }
        return total;
    }

    public int getTrackedHiddenBlockCount() {
        int total = 0;
        for (Map<Long, Set<BlockPos>> byChunk : hiddenByChunkCache.values()) {
            for (Set<BlockPos> set : byChunk.values()) {
                total += set.size();
            }
        }
        return total;
    }

    public int getMaskedBlockCount() {
        int total = 0;
        for (Set<BlockPos> set : currentlyMaskedByPlayer.values()) {
            total += set.size();
        }
        return total;
    }

    public int getHiddenEntityCount() {
        int total = 0;
        for (Set<UUID> set : currentlyHiddenEntitiesByPlayer.values()) {
            total += set.size();
        }
        return total;
    }

    public int getMaskCacheSize() {
        return maskCache.size();
    }

    public int getTrackedPlayerCount() {
        return loadedChunksByPlayer.size();
    }

    public long getUptimeMillis() {
        return System.currentTimeMillis() - createdAtMillis;
    }

    public void resetStats() {
        moveEventsSeen = 0L;
        moveRefreshesPerformed = 0L;

        chunkScans = 0L;
        chunkScanNanosTotal = 0L;
        chunkScanNanosMax = 0L;

        chunkSendCalls = 0L;
        chunkSendNanosTotal = 0L;
        chunkSendNanosMax = 0L;

        nearbyRefreshCalls = 0L;
        nearbyRefreshNanosTotal = 0L;
        nearbyRefreshNanosMax = 0L;

        entityRefreshCalls = 0L;
        entityRefreshNanosTotal = 0L;
        entityRefreshNanosMax = 0L;

        singleBlockUpdateCalls = 0L;
        singleBlockUpdateNanosTotal = 0L;
        singleBlockUpdateNanosMax = 0L;

        getOrCreateMaskCalls = 0L;
        getOrCreateMaskNanosTotal = 0L;
        getOrCreateMaskNanosMax = 0L;

        findBestMaskCalls = 0L;
        findBestMaskNanosTotal = 0L;
        findBestMaskNanosMax = 0L;

        bfsCalls = 0L;
        bfsNanosTotal = 0L;
        bfsNanosMax = 0L;
    }

    public long getChunkScans() {
        return chunkScans;
    }

    public double getChunkScanAvgMs() {
        return avgMs(chunkScanNanosTotal, chunkScans);
    }

    public double getChunkScanMaxMs() {
        return ms(chunkScanNanosMax);
    }

    public long getChunkSendCalls() {
        return chunkSendCalls;
    }

    public double getChunkSendAvgMs() {
        return avgMs(chunkSendNanosTotal, chunkSendCalls);
    }

    public double getChunkSendMaxMs() {
        return ms(chunkSendNanosMax);
    }

    public long getNearbyRefreshCalls() {
        return nearbyRefreshCalls;
    }

    public double getNearbyRefreshAvgMs() {
        return avgMs(nearbyRefreshNanosTotal, nearbyRefreshCalls);
    }

    public double getNearbyRefreshMaxMs() {
        return ms(nearbyRefreshNanosMax);
    }

    public long getEntityRefreshCalls() {
        return entityRefreshCalls;
    }

    public double getEntityRefreshAvgMs() {
        return avgMs(entityRefreshNanosTotal, entityRefreshCalls);
    }

    public double getEntityRefreshMaxMs() {
        return ms(entityRefreshNanosMax);
    }

    public long getSingleBlockUpdateCalls() {
        return singleBlockUpdateCalls;
    }

    public double getSingleBlockUpdateAvgMs() {
        return avgMs(singleBlockUpdateNanosTotal, singleBlockUpdateCalls);
    }

    public double getSingleBlockUpdateMaxMs() {
        return ms(singleBlockUpdateNanosMax);
    }

    public long getGetOrCreateMaskCalls() {
        return getOrCreateMaskCalls;
    }

    public double getGetOrCreateMaskAvgMs() {
        return avgMs(getOrCreateMaskNanosTotal, getOrCreateMaskCalls);
    }

    public double getGetOrCreateMaskMaxMs() {
        return ms(getOrCreateMaskNanosMax);
    }

    public long getFindBestMaskCalls() {
        return findBestMaskCalls;
    }

    public double getFindBestMaskAvgMs() {
        return avgMs(findBestMaskNanosTotal, findBestMaskCalls);
    }

    public double getFindBestMaskMaxMs() {
        return ms(findBestMaskNanosMax);
    }

    public long getBfsCalls() {
        return bfsCalls;
    }

    public double getBfsAvgMs() {
        return avgMs(bfsNanosTotal, bfsCalls);
    }

    public double getBfsMaxMs() {
        return ms(bfsNanosMax);
    }

    private void recordChunkScan(long nanos) {
        chunkScans++;
        chunkScanNanosTotal += nanos;
        if (nanos > chunkScanNanosMax) {
            chunkScanNanosMax = nanos;
        }
    }

    private void recordChunkSend(long nanos) {
        chunkSendCalls++;
        chunkSendNanosTotal += nanos;
        if (nanos > chunkSendNanosMax) {
            chunkSendNanosMax = nanos;
        }
    }

    private void recordNearbyRefresh(long nanos) {
        nearbyRefreshCalls++;
        nearbyRefreshNanosTotal += nanos;
        if (nanos > nearbyRefreshNanosMax) {
            nearbyRefreshNanosMax = nanos;
        }
    }

    private void recordEntityRefresh(long nanos) {
        entityRefreshCalls++;
        entityRefreshNanosTotal += nanos;
        if (nanos > entityRefreshNanosMax) {
            entityRefreshNanosMax = nanos;
        }
    }

    private void recordSingleBlockUpdate(long nanos) {
        singleBlockUpdateCalls++;
        singleBlockUpdateNanosTotal += nanos;
        if (nanos > singleBlockUpdateNanosMax) {
            singleBlockUpdateNanosMax = nanos;
        }
    }

    private void recordGetOrCreateMask(long nanos) {
        getOrCreateMaskCalls++;
        getOrCreateMaskNanosTotal += nanos;
        if (nanos > getOrCreateMaskNanosMax) {
            getOrCreateMaskNanosMax = nanos;
        }
    }

    private void recordFindBestMask(long nanos) {
        findBestMaskCalls++;
        findBestMaskNanosTotal += nanos;
        if (nanos > findBestMaskNanosMax) {
            findBestMaskNanosMax = nanos;
        }
    }

    private void recordBfs(long nanos) {
        bfsCalls++;
        bfsNanosTotal += nanos;
        if (nanos > bfsNanosMax) {
            bfsNanosMax = nanos;
        }
    }

    private double avgMs(long totalNanos, long count) {
        return count == 0L ? 0.0D : (totalNanos / 1_000_000.0D) / count;
    }

    private double ms(long nanos) {
        return nanos / 1_000_000.0D;
    }

    public static String formatMs(double ms) {
        return String.format("%.3f", ms);
    }

    public static String formatDuration(long millis) {
        long seconds = millis / 1000L;
        long minutes = seconds / 60L;
        long hours = minutes / 60L;

        seconds %= 60L;
        minutes %= 60L;

        if (hours > 0L) {
            return hours + "h " + minutes + "m " + seconds + "s";
        }
        if (minutes > 0L) {
            return minutes + "m " + seconds + "s";
        }
        return seconds + "s";
    }
}
