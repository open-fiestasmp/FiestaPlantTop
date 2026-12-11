package org.openfiestasmp.planttop;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import org.ayosynk.landClaimPlugin.api.LandClaimAPI;
import org.ayosynk.landClaimPlugin.api.event.ClaimCreateEvent;
import org.ayosynk.landClaimPlugin.api.event.ClaimDeleteEvent;
import org.ayosynk.landClaimPlugin.api.event.ClaimTransferEvent;
import org.ayosynk.landClaimPlugin.models.ClaimProfile;
import org.ayosynk.landClaimPlugin.models.ChunkPosition;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class PlantTopPlugin extends JavaPlugin implements Listener {
    private record ClaimOwner(UUID id, String name) {}

    private final PlantIndex index = new PlantIndex();
    private final Map<PlantIndex.ChunkKey, ClaimOwner> claimOwners = new HashMap<>();
    private final Queue<PlantIndex.ChunkKey> scanQueue = new ArrayDeque<>();
    private final Set<PlantIndex.ChunkKey> queuedScans = new HashSet<>();
    private final Set<PlantIndex.ChunkKey> failedScans = new HashSet<>();
    private final Map<PlantIndex.ChunkKey, Long> lastScanned = new HashMap<>();

    private LandClaimAPI claims;
    private CropCatalog catalog;
    private IndexStore store;
    private ExecutorService worker;
    private PlantIndex.ChunkKey scanning;
    private volatile boolean storeLoaded;
    private boolean indexComplete;
    private volatile boolean dirty;
    private int initialScanTotal;
    private int initialScansFinished;
    private int leaderboardSize;
    private long reconcileIntervalMs;
    private long scanIntervalTicks;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        claims = LandClaimAPI.getInstance();
        if (claims == null) {
            getLogger().severe("LandClaimPlugin API is unavailable; disabling FiestaPlantTop.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        catalog = loadCatalog();
        leaderboardSize = Math.max(1, Math.min(50, getConfig().getInt("leaderboard-size", 10)));
        reconcileIntervalMs = Math.max(1, getConfig().getLong("reconcile-on-chunk-load-minutes", 30))
                * 60_000L;
        scanIntervalTicks = Math.max(1, getConfig().getLong("scan-interval-ticks", 20));
        store = new IndexStore(getDataFolder().toPath().resolve("index.dat"));
        worker = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "FiestaPlantTop-worker");
            thread.setDaemon(true);
            return thread;
        });
        try {
            index.load(store.load());
            storeLoaded = true;
        } catch (IOException e) {
            getLogger().log(Level.WARNING,
                    "Plant index could not be read; rebuilding from current claim chunks. The old file is retained until a complete rebuild.", e);
            index.load(List.of());
        }

        syncClaims();
        getServer().getPluginManager().registerEvents(this, this);
        PluginCommand command = getCommand("planttop");
        if (command == null) {
            getLogger().severe("planttop is missing from plugin.yml; disabling FiestaPlantTop.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        PlantTopCommand executor = new PlantTopCommand(this);
        command.setExecutor(executor);
        command.setTabCompleter(executor);
        PluginCommand ownersCommand = getCommand("plantowners");
        if (ownersCommand == null) {
            getLogger().severe("plantowners is missing from plugin.yml; disabling FiestaPlantTop.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        ownersCommand.setExecutor(executor);
        ownersCommand.setTabCompleter(executor);
        getServer().getScheduler().runTaskTimer(this, this::scanNextChunk, 1L, scanIntervalTicks);
        long saveTicks = Math.max(20, getConfig().getLong("save-interval-seconds", 30) * 20);
        getServer().getScheduler().runTaskTimer(this, this::saveIfDirty, saveTicks, saveTicks);
        completeIfReady();
        getLogger().info("Plant index queued for " + claimOwners.size() + " claimed chunks; tracking "
                + catalog.configuredTypes().size() + " plant types.");
    }

    @Override
    public void onDisable() {
        if (worker == null) {
            return;
        }
        worker.shutdown();
        try {
            if (!worker.awaitTermination(2, TimeUnit.SECONDS)) {
                worker.shutdownNow();
                worker.awaitTermination(1, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            worker.shutdownNow();
        }
        if (store != null && (storeLoaded || indexComplete)) {
            try {
                store.save(index.snapshot());
            } catch (IOException e) {
                getLogger().log(Level.SEVERE, "Could not save plant index during shutdown.", e);
            }
        }
    }

    private CropCatalog loadCatalog() {
        List<String> configured = getConfig().getStringList("tracked-blocks");
        Set<String> materials = new HashSet<>();
        for (String value : configured) {
            Material material = Material.matchMaterial(value);
            if (material == null) {
                getLogger().warning("Ignoring unknown tracked block material: " + value);
                continue;
            }
            materials.add(material.name());
        }
        CropCatalog result = CropCatalog.fromMaterials(materials);
        Set<String> supportedMaterials = new HashSet<>();
        result.configuredTypes().forEach(type -> supportedMaterials.add(type.material()));
        for (String material : materials) {
            if (!supportedMaterials.contains(material)) {
                getLogger().warning("No leaderboard label is defined for tracked material " + material + ".");
            }
        }
        return result;
    }

    private void syncClaims() {
        Map<PlantIndex.ChunkKey, ClaimOwner> current = new HashMap<>();
        Collection<ClaimProfile> profiles = claims.getAllClaimProfiles();
        if (profiles != null) {
            for (ClaimProfile profile : profiles) {
                UUID ownerId = profile.getOwnerId();
                if (ownerId == null || profile.getOwnedChunks() == null) {
                    continue;
                }
                ClaimOwner owner = new ClaimOwner(ownerId, safeName(profile.getDisplayOwnerName()));
                for (ChunkPosition chunk : profile.getOwnedChunks()) {
                    current.put(new PlantIndex.ChunkKey(chunk.world(), chunk.x(), chunk.z()), owner);
                }
            }
        }
        claimOwners.clear();
        claimOwners.putAll(current);
        index.retain(current.keySet());
        current.forEach((key, owner) -> index.setOwner(key, owner.id(), owner.name()));
        scanQueue.clear();
        queuedScans.clear();
        failedScans.clear();
        initialScanTotal = current.size();
        initialScansFinished = 0;
        indexComplete = current.isEmpty();
        for (PlantIndex.ChunkKey key : current.keySet()) {
            queueScan(key);
        }
    }

    private void queueScan(PlantIndex.ChunkKey key) {
        if (!claimOwners.containsKey(key)) {
            return;
        }
        if (key.equals(scanning)) {
            index.invalidateScan(key);
            return;
        }
        if (queuedScans.add(key)) {
            scanQueue.add(key);
            indexComplete = false;
        }
    }

    private void scanNextChunk() {
        if (scanning != null) {
            return;
        }
        PlantIndex.ChunkKey key = scanQueue.poll();
        if (key == null) {
            completeIfReady();
            return;
        }
        queuedScans.remove(key);
        ClaimOwner owner = claimOwners.get(key);
        if (owner == null) {
            completeIfReady();
            return;
        }
        World world = Bukkit.getWorld(key.world());
        if (world == null || !world.isChunkGenerated(key.x(), key.z())) {
            failedScans.add(key);
            getLogger().warning("A claimed chunk could not be indexed because its world or saved chunk is unavailable.");
            completeIfReady();
            return;
        }

        scanning = key;
        try {
            Chunk chunk = world.getChunkAt(key.x(), key.z());
            ChunkSnapshot snapshot = chunk.getChunkSnapshot(false, false, false, false);
            int minY = world.getMinHeight();
            int maxY = world.getMaxHeight();
            long version = index.version(key);
            worker.execute(() -> {
                Map<String, Long> counts;
                try {
                    counts = PlantScanner.scan(snapshot, minY, maxY, catalog);
                } catch (RuntimeException e) {
                    runMain(() -> finishScan(key, version, null, e));
                    return;
                }
                runMain(() -> finishScan(key, version, counts, null));
            });
        } catch (RuntimeException e) {
            scanning = null;
            failedScans.add(key);
            getLogger().log(Level.WARNING, "Could not snapshot a claimed chunk for indexing.", e);
            completeIfReady();
        }
    }

    private void runMain(Runnable task) {
        try {
            getServer().getScheduler().runTask(this, task);
        } catch (IllegalStateException ignored) {
            // The server is shutting down; the last saved index is reconciled on the next start.
        }
    }

    private void finishScan(PlantIndex.ChunkKey key, long version,
                            Map<String, Long> counts, RuntimeException error) {
        scanning = null;
        ClaimOwner currentOwner = claimOwners.get(key);
        if (currentOwner == null) {
            failedScans.remove(key);
            index.removeChunk(key);
            completeIfReady();
            return;
        }
        if (error != null) {
            failedScans.add(key);
            getLogger().log(Level.WARNING, "Could not count crops in a claimed chunk.", error);
            completeIfReady();
            return;
        }
        boolean applied = index.replaceFromScan(key, currentOwner.id(), currentOwner.name(),
                counts, version);
        if (!applied) {
            queueScan(key);
            return;
        }
        failedScans.remove(key);
        lastScanned.put(key, System.currentTimeMillis());
        initialScansFinished++;
        dirty = true;
        completeIfReady();
    }

    private void completeIfReady() {
        if (scanning == null && scanQueue.isEmpty() && failedScans.isEmpty()) {
            indexComplete = true;
            if (!storeLoaded) {
                dirty = true;
            }
        }
    }

    private void saveIfDirty() {
        if (!dirty || (!storeLoaded && !indexComplete)) {
            return;
        }
        List<PlantIndex.ChunkData> snapshot = index.snapshot();
        dirty = false;
        worker.execute(() -> {
            try {
                store.save(snapshot);
                storeLoaded = true;
            } catch (IOException e) {
                dirty = true;
                getLogger().log(Level.SEVERE, "Could not save plant index; it will be retried.", e);
            }
        });
    }

    void rebuildIndex() {
        syncClaims();
        getLogger().info("A full claimed-crop index rebuild was requested.");
        if (claimOwners.isEmpty()) {
            completeIfReady();
            dirty = true;
        }
    }

    CropCatalog catalog() {
        return catalog;
    }

    PlantIndex index() {
        return index;
    }

    int leaderboardSize() {
        return leaderboardSize;
    }

    boolean isIndexComplete() {
        return indexComplete;
    }

    String progressText() {
        int finished = Math.min(initialScanTotal, initialScansFinished);
        int pending = scanQueue.size() + (scanning == null ? 0 : 1) + failedScans.size();
        if (!failedScans.isEmpty()) {
            return finished + "/" + initialScanTotal + " checked, " + failedScans.size() + " unavailable";
        }
        return finished + "/" + initialScanTotal + " checked; " + pending + " pending";
    }

    private void registerClaim(PlantIndex.ChunkKey key, ClaimProfile profile) {
        UUID ownerId = profile.getOwnerId();
        if (ownerId == null) {
            return;
        }
        ClaimOwner owner = new ClaimOwner(ownerId, safeName(profile.getDisplayOwnerName()));
        boolean newClaim = !claimOwners.containsKey(key);
        claimOwners.put(key, owner);
        index.setOwner(key, owner.id(), owner.name());
        failedScans.remove(key);
        if (newClaim) {
            initialScanTotal++;
        }
        queueScan(key);
    }

    private ClaimOwner ownerAt(Block block) {
        ClaimProfile profile = claims.getClaimAt(block.getLocation());
        if (profile == null || profile.getOwnerId() == null) {
            return null;
        }
        PlantIndex.ChunkKey key = key(block);
        ClaimOwner owner = new ClaimOwner(profile.getOwnerId(), safeName(profile.getDisplayOwnerName()));
        if (!claimOwners.containsKey(key)) {
            registerClaim(key, profile);
        }
        return owner;
    }

    private void applyBlockChange(Block block, String oldMaterial, String newMaterial) {
        CropCatalog.CropType removed = catalog.fromMaterial(oldMaterial).orElse(null);
        CropCatalog.CropType added = catalog.fromMaterial(newMaterial).orElse(null);
        if (removed == null && added == null) {
            return;
        }
        ClaimOwner owner = ownerAt(block);
        if (owner == null) {
            return;
        }
        index.changeBlock(key(block), owner.id(), owner.name(), removed, added);
        dirty = true;
    }

    private void rescanAffectedChunks(Collection<Block> blocks, org.bukkit.block.BlockFace direction) {
        Set<PlantIndex.ChunkKey> affected = new HashSet<>();
        for (Block block : blocks) {
            addClaimedChunk(affected, block);
            addClaimedChunk(affected, block.getRelative(direction));
            addClaimedChunk(affected, block.getRelative(direction.getOppositeFace()));
        }
        for (PlantIndex.ChunkKey key : affected) {
            queueScan(key);
        }
    }

    private void addClaimedChunk(Set<PlantIndex.ChunkKey> result, Block block) {
        PlantIndex.ChunkKey key = key(block);
        if (claimOwners.containsKey(key) || claims.isChunkClaimed(key.world(), key.x(), key.z())) {
            result.add(key);
            if (!claimOwners.containsKey(key)) {
                ClaimProfile profile = claims.getClaimAt(key.world(), key.x(), key.z());
                if (profile != null) {
                    registerClaim(key, profile);
                }
            }
        }
    }

    private static PlantIndex.ChunkKey key(Block block) {
        return new PlantIndex.ChunkKey(block.getWorld().getName(), block.getX() >> 4, block.getZ() >> 4);
    }

    private static String safeName(String name) {
        if (name == null || name.isBlank()) {
            return "Unknown player";
        }
        String safe = name.replaceAll("[\\p{Cntrl}§]", "").trim();
        if (safe.isEmpty()) {
            return "Unknown player";
        }
        return safe.length() > 32 ? safe.substring(0, 32) : safe;
    }

    private boolean isTracked(Block block) {
        return catalog.fromMaterial(block.getType().name()).isPresent();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        applyBlockChange(event.getBlockPlaced(), event.getBlockReplacedState().getType().name(),
                event.getBlockPlaced().getType().name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        applyBlockChange(event.getBlock(), event.getBlock().getType().name(), Material.AIR.name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent event) {
        applyBlockChange(event.getBlock(), event.getBlock().getType().name(),
                event.getNewState().getType().name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent event) {
        applyBlockChange(event.getBlock(), event.getBlock().getType().name(),
                event.getNewState().getType().name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent event) {
        for (BlockState state : event.getBlocks()) {
            applyBlockChange(state.getBlock(), state.getBlock().getType().name(), state.getType().name());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        applyBlockChange(event.getBlock(), event.getBlock().getType().name(), Material.AIR.name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent event) {
        applyBlockChange(event.getBlock(), event.getBlock().getType().name(),
                event.getNewState().getType().name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        applyBlockChange(event.getBlock(), event.getBlock().getType().name(), event.getTo().name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        for (Block block : event.blockList()) {
            applyBlockChange(block, block.getType().name(), Material.AIR.name());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        for (Block block : event.blockList()) {
            applyBlockChange(block, block.getType().name(), Material.AIR.name());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPhysics(BlockPhysicsEvent event) {
        if (isTracked(event.getBlock())) {
            queueScan(key(event.getBlock()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(org.bukkit.event.block.BlockPistonExtendEvent event) {
        rescanAffectedChunks(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(org.bukkit.event.block.BlockPistonRetractEvent event) {
        rescanAffectedChunks(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClaimCreate(ClaimCreateEvent event) {
        PlantIndex.ChunkKey key = new PlantIndex.ChunkKey(
                event.getWorld(), event.getChunkX(), event.getChunkZ());
        registerClaim(key, event.getProfile());
        dirty = true;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClaimDelete(ClaimDeleteEvent event) {
        PlantIndex.ChunkKey key = new PlantIndex.ChunkKey(
                event.getWorld(), event.getChunkX(), event.getChunkZ());
        boolean wasClaimed = claimOwners.remove(key) != null;
        if (wasClaimed && initialScanTotal > 0) {
            initialScanTotal--;
        }
        if (queuedScans.remove(key)) {
            scanQueue.remove(key);
        }
        failedScans.remove(key);
        index.removeChunk(key);
        dirty = true;
        completeIfReady();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClaimTransfer(ClaimTransferEvent event) {
        ClaimProfile profile = event.getProfile();
        String name = safeName(profile.getDisplayOwnerName());
        UUID ownerId = event.getNewOwnerId();
        for (ChunkPosition position : profile.getOwnedChunks()) {
            PlantIndex.ChunkKey key = new PlantIndex.ChunkKey(
                    position.world(), position.x(), position.z());
            ClaimOwner owner = new ClaimOwner(ownerId, name);
            claimOwners.put(key, owner);
            index.setOwner(key, owner.id(), owner.name());
            dirty = true;
            queueScan(key);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        PlantIndex.ChunkKey key = new PlantIndex.ChunkKey(event.getWorld().getName(),
                event.getChunk().getX(), event.getChunk().getZ());
        if (!claimOwners.containsKey(key)) {
            return;
        }
        long last = lastScanned.getOrDefault(key, 0L);
        if (System.currentTimeMillis() - last >= reconcileIntervalMs) {
            queueScan(key);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent event) {
        for (PlantIndex.ChunkKey key : List.copyOf(failedScans)) {
            if (key.world().equals(event.getWorld().getName())) {
                failedScans.remove(key);
                queueScan(key);
            }
        }
    }
}
