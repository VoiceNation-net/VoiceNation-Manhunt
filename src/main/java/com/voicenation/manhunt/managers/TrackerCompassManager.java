package com.voicenation.manhunt.managers;

import com.voicenation.manhunt.VoiceNationManhunt;
import com.voicenation.manhunt.WorldManager;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.CompassMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class TrackerCompassManager {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private record PortalPosition(Location location, long recordedAt) {}
    private record TrackingTarget(Location location, String displayName) {}

    private final VoiceNationManhunt plugin;
    private final MatchManager matchManager;
    private final WorldManager worldManager;
    private final NamespacedKey trackerItemKey;
    private final Map<UUID, UUID> selectedRunners = new HashMap<>();
    private final Map<UUID, Map<UUID, PortalPosition>> runnerPortals = new HashMap<>();
    private final Map<UUID, Long> updateCooldowns = new HashMap<>();

    public TrackerCompassManager(VoiceNationManhunt plugin, MatchManager matchManager, WorldManager worldManager) {
        this.plugin = plugin;
        this.matchManager = matchManager;
        this.worldManager = worldManager;
        trackerItemKey = new NamespacedKey(plugin, "manhunt_tracker_compass");
    }

    public boolean isTracker(ItemStack item) {
        return item != null && item.getType().isAir() == false && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(trackerItemKey, PersistentDataType.BYTE);
    }

    public void giveTracker(Player player) {
        removeTrackers(player);
        ItemStack compass = new ItemStack(org.bukkit.Material.COMPASS);
        CompassMeta meta = (CompassMeta) compass.getItemMeta();
        meta.displayName(MINI_MESSAGE.deserialize("<red>Tracker: Next Speedrunner</red>")
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
        meta.setUnbreakable(true);
        meta.addEnchant(Enchantment.VANISHING_CURSE, 1, true);
        meta.getPersistentDataContainer().set(trackerItemKey, PersistentDataType.BYTE, (byte) 1);
        compass.setItemMeta(meta);
        int slot = player.getInventory().firstEmpty();
        if (slot < 0) slot = 0;
        player.getInventory().setItem(slot, compass);
    }

    public void updateTracker(Player hunter) {
        if (!consumeCooldown(hunter)) return;
        updateTrackerTarget(hunter);
    }

    private boolean consumeCooldown(Player hunter) {
        long now = System.currentTimeMillis();
        long availableAt = updateCooldowns.getOrDefault(hunter.getUniqueId(), 0L);
        if (availableAt > now) {
            long remainingMillis = availableAt - now;
            long remainingTenths = (remainingMillis + 99L) / 100L;
            hunter.sendActionBar(MINI_MESSAGE.deserialize("<red>Please wait briefly (<white>"
                    + String.format(java.util.Locale.ROOT, "%.1f", remainingTenths / 10.0)
                    + "s</white>)...</red>"));
            return false;
        }
        updateCooldowns.put(hunter.getUniqueId(), now + 1_000L);
        hunter.setCooldown(Material.COMPASS, 20);
        return true;
    }

    private boolean updateTrackerTarget(Player hunter) {
        TrackingTarget target = findTrackingTarget(hunter);
        if (target == null) {
            hunter.sendMessage(MINI_MESSAGE.deserialize(
                    "<red>No player in this dimension to track.</red>"));
            return false;
        }
        hunter.setCompassTarget(target.location());
        updateCompassMeta(hunter, target.location());
        hunter.sendMessage(MINI_MESSAGE.deserialize(
                "<green>Tracker updated (<white>" + MINI_MESSAGE.escapeTags(target.displayName())
                        + "</white>).</green>"));
        return true;
    }

    public void cycleTarget(Player hunter) {
        if (!consumeCooldown(hunter)) return;
        List<Player> runners = matchManager.livingRunners().stream()
                .sorted(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER))
                .toList();
        UUID current = selectedRunners.get(hunter.getUniqueId());
        if (runners.isEmpty()) {
            selectedRunners.remove(hunter.getUniqueId());
            updateItemNames(hunter, "Next Speedrunner");
            hunter.sendMessage(MINI_MESSAGE.deserialize("<yellow>Tracking: Next Speedrunner</yellow>"));
            return;
        }

        int currentIndex = -1;
        for (int index = 0; index < runners.size(); index++) {
            if (runners.get(index).getUniqueId().equals(current)) {
                currentIndex = index;
                break;
            }
        }
        if (currentIndex >= runners.size() - 1) {
            selectedRunners.remove(hunter.getUniqueId());
            updateItemNames(hunter, "Next Speedrunner");
            hunter.sendMessage(MINI_MESSAGE.deserialize("<yellow>Tracking: Next Speedrunner</yellow>"));
            updateTrackerTarget(hunter);
            return;
        }

        Player selected = runners.get(currentIndex + 1);
        selectedRunners.put(hunter.getUniqueId(), selected.getUniqueId());
        updateItemNames(hunter, selected.getName());
        hunter.sendMessage(MINI_MESSAGE.deserialize("<yellow>Tracking: <white>"
                + MINI_MESSAGE.escapeTags(selected.getName()) + "</white></yellow>"));
        updateTrackerTarget(hunter);
    }

    public void recordRunnerPortal(Player runner, PlayerPortalEvent event) {
        if (!matchManager.isSpeedrunner(runner.getUniqueId()) || !worldManager.isGameWorld(event.getFrom().getWorld())) {
            return;
        }
        recordPortal(runner.getUniqueId(), event.getFrom());
        Location destination = event.getTo();
        if (destination != null && worldManager.isGameWorld(destination.getWorld())) {
            recordPortal(runner.getUniqueId(), destination);
        }
    }

    public void clearMatchData() {
        selectedRunners.clear();
        runnerPortals.clear();
        updateCooldowns.clear();
    }

    public void runnerEliminated(UUID runnerId) {
        runnerPortals.remove(runnerId);
        for (Map.Entry<UUID, UUID> entry : selectedRunners.entrySet()) {
            if (!entry.getValue().equals(runnerId)
                    || !selectedRunners.remove(entry.getKey(), runnerId)) continue;
            Player hunter = org.bukkit.Bukkit.getPlayer(entry.getKey());
            if (hunter != null) {
                updateItemNames(hunter, "Next Speedrunner");
                updateTrackerTarget(hunter);
            }
        }
    }

    private TrackingTarget findTrackingTarget(Player hunter) {
        UUID selectedId = selectedRunners.get(hunter.getUniqueId());
        List<Player> targets = selectedId == null
                ? matchManager.livingRunners()
                : matchManager.livingRunners().stream()
                .filter(player -> player.getUniqueId().equals(selectedId))
                .toList();
        return targets.stream()
                .filter(player -> player.getWorld().equals(hunter.getWorld()))
                .min(Comparator.comparingDouble(player -> player.getLocation().distanceSquared(hunter.getLocation())))
                .map(player -> new TrackingTarget(player.getLocation().clone(), player.getName()))
                .orElseGet(() -> findPortalTarget(selectedId, hunter.getWorld()));
    }

    private TrackingTarget findPortalTarget(UUID selectedId, World hunterWorld) {
        if (matchManager.matchSettings().portalTrackingMode() != MatchSettings.PortalTrackingMode.ENABLED) return null;
        UUID targetWorldId = hunterWorld.getUID();
        if (selectedId != null) {
            PortalPosition position = runnerPortals.getOrDefault(selectedId, Map.of()).get(targetWorldId);
            return position == null ? null : new TrackingTarget(position.location().clone(),
                    playerName(selectedId) + "'s last portal");
        }
        UUID mostRecentRunner = null;
        PortalPosition mostRecentPortal = null;
        for (Player runner : matchManager.livingRunners()) {
            UUID runnerId = runner.getUniqueId();
            PortalPosition position = runnerPortals.getOrDefault(runnerId, Map.of()).get(targetWorldId);
            if (position != null && (mostRecentPortal == null
                    || position.recordedAt() > mostRecentPortal.recordedAt())) {
                mostRecentRunner = runnerId;
                mostRecentPortal = position;
            }
        }
        return mostRecentPortal == null ? null : new TrackingTarget(mostRecentPortal.location().clone(),
                playerName(mostRecentRunner) + "'s last portal");
    }

    private String playerName(UUID playerId) {
        Player player = org.bukkit.Bukkit.getPlayer(playerId);
        return player == null ? "Speedrunner" : player.getName();
    }

    private void recordPortal(UUID runnerId, Location location) {
        runnerPortals.computeIfAbsent(runnerId, ignored -> new HashMap<>())
                .put(location.getWorld().getUID(), new PortalPosition(location.clone(), System.currentTimeMillis()));
    }

    private void updateCompassMeta(Player hunter, Location target) {
        for (int slot = 0; slot < hunter.getInventory().getSize(); slot++) {
            ItemStack item = hunter.getInventory().getItem(slot);
            if (!isTracker(item)) continue;
            CompassMeta meta = (CompassMeta) item.getItemMeta();
            meta.setLodestone(target);
            meta.setLodestoneTracked(false);
            item.setItemMeta(meta);
        }
    }

    private void updateItemNames(Player hunter, String targetName) {
        String display = "<red>Tracker: <white>" + MINI_MESSAGE.escapeTags(targetName) + "</white></red>";
        for (int slot = 0; slot < hunter.getInventory().getSize(); slot++) {
            ItemStack item = hunter.getInventory().getItem(slot);
            if (!isTracker(item)) continue;
            CompassMeta meta = (CompassMeta) item.getItemMeta();
            meta.displayName(MINI_MESSAGE.deserialize(display)
                    .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            item.setItemMeta(meta);
        }
    }

    private void removeTrackers(Player player) {
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
            if (isTracker(player.getInventory().getItem(slot))) player.getInventory().setItem(slot, null);
        }
    }
}
