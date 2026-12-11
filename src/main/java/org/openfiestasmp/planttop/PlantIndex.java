package org.openfiestasmp.planttop;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class PlantIndex {
    public record ChunkKey(String world, int x, int z) {}

    public record ChunkData(ChunkKey key, UUID ownerId, String ownerName, Map<String, Long> counts) {
        public ChunkData {
            ownerName = ownerName == null ? "" : ownerName;
            counts = Map.copyOf(counts);
        }
    }

    public record OwnerCount(UUID ownerId, String ownerName, long count) {}

    private static final class MutableChunk {
        private UUID ownerId;
        private String ownerName;
        private final Map<String, Long> counts = new HashMap<>();

        private MutableChunk(UUID ownerId, String ownerName) {
            this.ownerId = ownerId;
            this.ownerName = ownerName;
        }
    }

    private final Map<ChunkKey, MutableChunk> chunks = new HashMap<>();
    private final Map<ChunkKey, Long> versions = new HashMap<>();

    public synchronized void load(List<ChunkData> data) {
        chunks.clear();
        versions.clear();
        for (ChunkData entry : data) {
            MutableChunk chunk = new MutableChunk(entry.ownerId(), entry.ownerName());
            entry.counts().forEach((crop, count) -> {
                if (count != null && count > 0) {
                    chunk.counts.put(crop, count);
                }
            });
            chunks.put(entry.key(), chunk);
        }
    }

    public synchronized List<ChunkData> snapshot() {
        List<ChunkData> result = new ArrayList<>(chunks.size());
        chunks.forEach((key, chunk) -> result.add(
                new ChunkData(key, chunk.ownerId, chunk.ownerName, chunk.counts)));
        result.sort(Comparator.comparing((ChunkData row) -> row.key().world())
                .thenComparingInt(row -> row.key().x())
                .thenComparingInt(row -> row.key().z()));
        return List.copyOf(result);
    }

    public synchronized long version(ChunkKey key) {
        return versions.getOrDefault(key, 0L);
    }

    public synchronized void invalidateScan(ChunkKey key) {
        versions.merge(key, 1L, Long::sum);
    }

    public synchronized boolean replaceFromScan(ChunkKey key, UUID ownerId, String ownerName,
                                                 Map<String, Long> counts, long expectedVersion) {
        if (version(key) != expectedVersion) {
            return false;
        }
        MutableChunk replacement = new MutableChunk(ownerId, ownerName);
        counts.forEach((crop, count) -> {
            if (count != null && count > 0) {
                replacement.counts.put(crop, count);
            }
        });
        chunks.put(key, replacement);
        return true;
    }

    public synchronized void setOwner(ChunkKey key, UUID ownerId, String ownerName) {
        if (ownerId == null) {
            return;
        }
        versions.merge(key, 1L, Long::sum);
        MutableChunk chunk = chunks.computeIfAbsent(key, ignored -> new MutableChunk(ownerId, ownerName));
        chunk.ownerId = ownerId;
        chunk.ownerName = ownerName == null ? "" : ownerName;
    }

    public synchronized void changeBlock(ChunkKey key, UUID ownerId, String ownerName,
                                         CropCatalog.CropType removed, CropCatalog.CropType added) {
        if (ownerId == null) {
            return;
        }
        if (removed == null && added == null) {
            return;
        }
        if (removed != null && added != null && removed.key().equals(added.key())) {
            return;
        }
        versions.merge(key, 1L, Long::sum);
        MutableChunk chunk = chunks.computeIfAbsent(key, ignored -> new MutableChunk(ownerId, ownerName));
        chunk.ownerId = ownerId;
        chunk.ownerName = ownerName == null ? "" : ownerName;
        if (removed != null) {
            long next = chunk.counts.getOrDefault(removed.key(), 0L) - 1;
            if (next <= 0) {
                chunk.counts.remove(removed.key());
            } else {
                chunk.counts.put(removed.key(), next);
            }
        }
        if (added != null) {
            chunk.counts.merge(added.key(), 1L, Long::sum);
        }
    }

    public synchronized void removeChunk(ChunkKey key) {
        versions.merge(key, 1L, Long::sum);
        chunks.remove(key);
    }

    public synchronized void retain(Set<ChunkKey> claimed) {
        Set<ChunkKey> remove = new HashSet<>(chunks.keySet());
        remove.removeAll(claimed);
        for (ChunkKey key : remove) {
            removeChunk(key);
        }
    }

    public synchronized Map<String, Long> cropTotals() {
        Map<String, Long> totals = new HashMap<>();
        for (MutableChunk chunk : chunks.values()) {
            chunk.counts.forEach((crop, count) -> totals.merge(crop, count, Long::sum));
        }
        return totals;
    }

    public synchronized List<OwnerCount> ownersForCrop(String crop) {
        Map<UUID, OwnerCount> totals = new HashMap<>();
        for (MutableChunk chunk : chunks.values()) {
            long count = chunk.counts.getOrDefault(crop, 0L);
            if (count == 0 || chunk.ownerId == null) {
                continue;
            }
            OwnerCount previous = totals.get(chunk.ownerId);
            String name = chunk.ownerName == null || chunk.ownerName.isBlank()
                    ? "Unknown player" : chunk.ownerName;
            if (previous != null && previous.ownerName().compareToIgnoreCase(name) < 0) {
                name = previous.ownerName();
            }
            totals.put(chunk.ownerId, new OwnerCount(chunk.ownerId, name,
                    count + (previous == null ? 0 : previous.count())));
        }
        return totals.values().stream()
                .sorted(Comparator.comparingLong(OwnerCount::count).reversed()
                        .thenComparing(OwnerCount::ownerName, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(entry -> entry.ownerId().toString()))
                .toList();
    }
}
