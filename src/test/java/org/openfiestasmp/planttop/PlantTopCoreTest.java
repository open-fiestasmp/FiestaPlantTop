package org.openfiestasmp.planttop;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class PlantTopCoreTest {
    public static void main(String[] args) throws Exception {
        aliasesResolve();
        chunkChangesAndOwnerRanking();
        invalidatedScansAreRejected();
        scanCountsOnlyConfiguredPlants();
        indexRoundTripsAndRejectsTruncation();
        System.out.println("FiestaPlantTop core tests passed.");
    }

    private static void aliasesResolve() {
        CropCatalog catalog = catalog();
        check(catalog.fromQuery("carrots").orElseThrow().key().equals("carrot"),
                "carrot alias should resolve");
        check(catalog.fromQuery("sweet berry bush").orElseThrow().key().equals("sweet_berry_bush"),
                "multiword crop should resolve");
        check(catalog.fromMaterial("POTATOES").orElseThrow().key().equals("potato"),
                "material should resolve to crop key");
    }

    private static void chunkChangesAndOwnerRanking() {
        CropCatalog catalog = catalog();
        CropCatalog.CropType carrot = catalog.fromQuery("carrot").orElseThrow();
        PlantIndex index = new PlantIndex();
        UUID ownerA = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID ownerB = UUID.fromString("00000000-0000-0000-0000-000000000002");
        PlantIndex.ChunkKey first = new PlantIndex.ChunkKey("world", 1, 2);
        PlantIndex.ChunkKey second = new PlantIndex.ChunkKey("world", 3, 4);

        index.changeBlock(first, ownerA, "owner-a", null, carrot);
        index.changeBlock(first, ownerA, "owner-a", null, carrot);
        index.changeBlock(second, ownerB, "owner-b", null, carrot);
        index.changeBlock(second, ownerB, "owner-b", null, carrot);
        index.changeBlock(second, ownerB, "owner-b", null, carrot);
        check(index.cropTotals().get("carrot") == 5L, "crop total should add plant blocks");
        check(index.ownersForCrop("carrot").get(0).ownerId().equals(ownerB),
                "owner totals should sort by count descending");

        index.changeBlock(first, ownerA, "owner-a", carrot, null);
        check(index.cropTotals().get("carrot") == 4L, "breaking a plant should decrement the total");
        index.changeBlock(first, ownerA, "owner-a", carrot, null);
        check(index.cropTotals().get("carrot") == 3L, "count must not become negative");

        long version = index.version(first);
        index.changeBlock(first, ownerA, "owner-a", null, carrot);
        check(!index.replaceFromScan(first, ownerA, "owner-a", Map.of("carrot", 99L), version),
                "a scan older than an event update must be rejected");
        check(index.version(first) > version, "event should advance the chunk version");

        index.setOwner(first, ownerB, "owner-b");
        List<PlantIndex.OwnerCount> totals = index.ownersForCrop("carrot");
        check(totals.size() == 1 && totals.get(0).ownerId().equals(ownerB),
                "claim ownership change should move its counts to the new owner");
    }

    private static void scanCountsOnlyConfiguredPlants() {
        CropCatalog catalog = catalog();
        Map<String, String> blocks = Map.of(
                "0:0:0", "CARROTS",
                "1:0:0", "CARROTS",
                "0:1:0", "WHEAT",
                "2:1:2", "STONE");
        Map<String, Long> result = PlantScanner.count(0, 2,
                (x, y, z) -> blocks.getOrDefault(x + ":" + y + ":" + z, "AIR"), catalog);
        check(result.get("carrot") == 2L, "scan should count both carrot blocks");
        check(result.get("wheat") == 1L, "scan should count wheat");
        check(!result.containsKey("stone"), "unconfigured blocks must be ignored");
    }

    private static void invalidatedScansAreRejected() {
        PlantIndex index = new PlantIndex();
        UUID owner = UUID.fromString("00000000-0000-0000-0000-000000000004");
        PlantIndex.ChunkKey key = new PlantIndex.ChunkKey("world", 8, -3);
        long scanVersion = index.version(key);

        index.invalidateScan(key);

        check(!index.replaceFromScan(key, owner, "player", Map.of("carrot", 12L), scanVersion),
                "a rescan request during a scan must reject the older snapshot");
    }

    private static void indexRoundTripsAndRejectsTruncation() throws Exception {
        Path dir = Files.createTempDirectory("planttop-test-");
        Path file = dir.resolve("index.dat");
        try {
            UUID owner = UUID.fromString("00000000-0000-0000-0000-000000000003");
            PlantIndex.ChunkData row = new PlantIndex.ChunkData(
                    new PlantIndex.ChunkKey("world_nether", -2, 7), owner, "player",
                    Map.of("carrot", 12L, "wheat", 3L));
            IndexStore store = new IndexStore(file);
            store.save(List.of(row));
            List<PlantIndex.ChunkData> loaded = store.load();
            check(loaded.size() == 1, "one chunk should be restored");
            check(loaded.get(0).equals(row), "stored row should round trip");

            Files.write(file, new byte[]{1, 2, 3});
            try {
                store.load();
                throw new AssertionError("truncated index should be rejected");
            } catch (IOException expected) {
                check(true, "corrupt file retained for reconciliation");
            }
        } finally {
            Files.deleteIfExists(file.resolveSibling(file.getFileName() + ".tmp"));
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    private static CropCatalog catalog() {
        return CropCatalog.fromMaterials(CropCatalog.supportedTypes().stream()
                .map(CropCatalog.CropType::material).toList());
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
