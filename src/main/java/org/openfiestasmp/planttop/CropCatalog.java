package org.openfiestasmp.planttop;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class CropCatalog {
    public record CropType(String key, String label, String material) {}

    private static final List<CropType> TYPES = List.of(
            new CropType("carrot", "carrot", "CARROTS"),
            new CropType("potato", "potato", "POTATOES"),
            new CropType("wheat", "wheat", "WHEAT"),
            new CropType("beetroot", "beetroot", "BEETROOTS"),
            new CropType("nether_wart", "nether wart", "NETHER_WART"),
            new CropType("cocoa", "cocoa", "COCOA"),
            new CropType("sweet_berry_bush", "sweet berry bush", "SWEET_BERRY_BUSH"),
            new CropType("melon_stem", "melon stem", "MELON_STEM"),
            new CropType("attached_melon_stem", "attached melon stem", "ATTACHED_MELON_STEM"),
            new CropType("pumpkin_stem", "pumpkin stem", "PUMPKIN_STEM"),
            new CropType("attached_pumpkin_stem", "attached pumpkin stem", "ATTACHED_PUMPKIN_STEM"),
            new CropType("sugar_cane", "sugar cane", "SUGAR_CANE"),
            new CropType("bamboo", "bamboo", "BAMBOO"),
            new CropType("cactus", "cactus", "CACTUS"),
            new CropType("kelp", "kelp", "KELP"),
            new CropType("kelp_plant", "kelp plant", "KELP_PLANT"),
            new CropType("torchflower", "torchflower", "TORCHFLOWER_CROP"),
            new CropType("pitcher_plant", "pitcher plant", "PITCHER_CROP")
    );

    private final Map<String, CropType> byMaterial;
    private final Map<String, CropType> byQuery;
    private final List<CropType> configuredTypes;

    private CropCatalog(Collection<String> configuredMaterials) {
        Map<String, CropType> materials = new HashMap<>();
        Map<String, CropType> queries = new HashMap<>();
        List<CropType> configured = new ArrayList<>();
        for (CropType type : TYPES) {
            if (!configuredMaterials.contains(type.material())) {
                continue;
            }
            materials.put(type.material(), type);
            queries.put(type.key(), type);
            queries.put(normalize(type.label()), type);
            queries.put(normalize(type.material()), type);
            configured.add(type);
        }
        aliases(queries, "carrot", "carrots");
        aliases(queries, "potato", "potatoes");
        aliases(queries, "beetroot", "beetroots", "beets");
        aliases(queries, "nether_wart", "netherwart", "netherwarts");
        aliases(queries, "sweet_berry_bush", "berries", "sweet_berries");
        aliases(queries, "sugar_cane", "sugarcane");
        aliases(queries, "melon_stem", "melon");
        aliases(queries, "pumpkin_stem", "pumpkin");
        aliases(queries, "torchflower", "torchflower_crop");
        byMaterial = Map.copyOf(materials);
        byQuery = Map.copyOf(queries);
        configuredTypes = List.copyOf(configured);
    }

    public static CropCatalog fromMaterials(Collection<String> materials) {
        List<String> normalized = materials.stream()
                .map(value -> value.toUpperCase(Locale.ROOT))
                .toList();
        return new CropCatalog(normalized);
    }

    public static List<CropType> supportedTypes() {
        return TYPES;
    }

    public List<CropType> configuredTypes() {
        return configuredTypes;
    }

    public Optional<CropType> fromMaterial(String material) {
        return Optional.ofNullable(byMaterial.get(material.toUpperCase(Locale.ROOT)));
    }

    public Optional<CropType> fromQuery(String query) {
        return Optional.ofNullable(byQuery.get(normalize(query)));
    }

    private static void aliases(Map<String, CropType> queries, String canonical, String... aliases) {
        CropType type = queries.get(canonical);
        if (type == null) {
            return;
        }
        for (String alias : aliases) {
            queries.put(normalize(alias), type);
        }
    }

    private static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
    }
}
