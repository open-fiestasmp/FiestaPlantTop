package org.openfiestasmp.planttop;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.ChunkSnapshot;

public final class PlantScanner {
    @FunctionalInterface
    public interface BlockTypeReader {
        String materialAt(int x, int y, int z);
    }

    private PlantScanner() {}

    public static Map<String, Long> scan(ChunkSnapshot snapshot, int minY, int maxY,
                                         CropCatalog catalog) {
        return count(minY, maxY,
                (x, y, z) -> snapshot.getBlockType(x, y, z).name(), catalog);
    }

    static Map<String, Long> count(int minY, int maxY, BlockTypeReader blocks,
                                   CropCatalog catalog) {
        Map<String, Long> counts = new HashMap<>();
        for (int y = minY; y < maxY; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    catalog.fromMaterial(blocks.materialAt(x, y, z)).ifPresent(crop ->
                            counts.merge(crop.key(), 1L, Long::sum));
                }
            }
        }
        return counts;
    }
}
