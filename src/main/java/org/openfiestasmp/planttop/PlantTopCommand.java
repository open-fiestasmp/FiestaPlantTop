package org.openfiestasmp.planttop;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

public final class PlantTopCommand implements CommandExecutor, TabCompleter {
    private final PlantTopPlugin plugin;

    public PlantTopCommand(PlantTopPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("plantowners")) {
            if (args.length != 1) {
                sender.sendMessage(Component.text("Usage: /plantowners <crop>", NamedTextColor.YELLOW));
                return true;
            }
            showOwnersForQuery(sender, args[0]);
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("rebuild")) {
            if (!sender.hasPermission("fiestaplanttop.admin")) {
                sender.sendMessage(Component.text("You don't have permission to rebuild the plant index.", NamedTextColor.RED));
                return true;
            }
            plugin.rebuildIndex();
            sender.sendMessage(Component.text("Claimed plant counts are being rebuilt in the background.", NamedTextColor.GREEN));
            return true;
        }
        if (args.length > 1) {
            sender.sendMessage(Component.text("Usage: /planttop [crop|rebuild]", NamedTextColor.YELLOW));
            return true;
        }
        if (args.length == 0) {
            showCropTotals(sender);
            return true;
        }
        showOwnersForQuery(sender, args[0]);
        return true;
    }

    private void showOwnersForQuery(CommandSender sender, String query) {
        CropCatalog.CropType crop = plugin.catalog().fromQuery(query).orElse(null);
        if (crop == null) {
            String choices = plugin.catalog().configuredTypes().stream()
                    .map(CropCatalog.CropType::key)
                    .collect(Collectors.joining(", "));
            sender.sendMessage(Component.text("Usage: /planttop <crop> or /plantowners <crop>", NamedTextColor.YELLOW));
            sender.sendMessage(Component.text("Crops: " + choices, NamedTextColor.GRAY));
            return;
        }
        showOwners(sender, crop);
    }

    private void showCropTotals(CommandSender sender) {
        Map<String, Long> totals = plugin.index().cropTotals();
        List<CropCount> rows = new ArrayList<>();
        for (CropCatalog.CropType crop : plugin.catalog().configuredTypes()) {
            long count = totals.getOrDefault(crop.key(), 0L);
            if (count > 0) {
                rows.add(new CropCount(crop, count));
            }
        }
        rows.sort(Comparator.comparingLong(CropCount::count).reversed()
                .thenComparing(row -> row.crop().label(), String.CASE_INSENSITIVE_ORDER));
        sender.sendMessage(Component.text("Planted crops on claimed land", NamedTextColor.GOLD));
        sendIndexState(sender);
        if (rows.isEmpty()) {
            sender.sendMessage(Component.text("No tracked crops are indexed yet.", NamedTextColor.GRAY));
            return;
        }
        int limit = Math.min(plugin.leaderboardSize(), rows.size());
        for (int i = 0; i < limit; i++) {
            CropCount row = rows.get(i);
            sender.sendMessage(Component.text((i + 1) + ". " + row.crop().label()
                    + ": " + row.count(), NamedTextColor.YELLOW));
        }
    }

    private void showOwners(CommandSender sender, CropCatalog.CropType crop) {
        List<PlantIndex.OwnerCount> rows = plugin.index().ownersForCrop(crop.key());
        sender.sendMessage(Component.text("Top claim owners for " + crop.label(), NamedTextColor.GOLD));
        sendIndexState(sender);
        if (rows.isEmpty()) {
            sender.sendMessage(Component.text("No " + crop.label() + " crops are indexed on claims.", NamedTextColor.GRAY));
            return;
        }
        int limit = Math.min(plugin.leaderboardSize(), rows.size());
        for (int i = 0; i < limit; i++) {
            PlantIndex.OwnerCount row = rows.get(i);
            sender.sendMessage(Component.text((i + 1) + ". " + row.ownerName()
                    + ": " + row.count(), NamedTextColor.YELLOW));
        }
    }

    private void sendIndexState(CommandSender sender) {
        if (!plugin.isIndexComplete()) {
            sender.sendMessage(Component.text("Indexing claims: " + plugin.progressText()
                    + ". Counts may change until indexing finishes.", NamedTextColor.GRAY));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(java.util.Locale.ROOT);
        List<String> choices = new ArrayList<>();
        if (sender.hasPermission("fiestaplanttop.admin") && "rebuild".startsWith(prefix)) {
            choices.add("rebuild");
        }
        plugin.catalog().configuredTypes().stream()
                .map(CropCatalog.CropType::key)
                .filter(value -> value.startsWith(prefix))
                .forEach(choices::add);
        return choices;
    }

    private record CropCount(CropCatalog.CropType crop, long count) {}
}
