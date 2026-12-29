package com.voicenation.manhunt.managers;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

public final class LobbyQueueManager {
    public enum LobbyState { WAITING, STARTING }
    public enum RoleChoice {
        SPEEDRUNNER("Speedrunner"),
        HUNTER("Hunter"),
        RANDOM("Random");

        private final String label;

        RoleChoice(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record RatioVoteSummary(String option, Map<String, Integer> counts) {}

    private record PrivateParty(UUID partyId, UUID leaderId) {}
    private record RoleAssignments(List<Player> speedrunners, List<Player> hunters, String ratio) {}

    private static final String CORE_CHANNEL = "voicenation:main";
    private static final String WAITING_LOBBY = "waiting_lobby";
    private static final String ADMIN_PERMISSION = "voicenation.manhunt.admin";
    private static final String VOTE_PERMISSION = "voicenation.manhunt.vote";
    private static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final int[] ANNOUNCEMENT_SECONDS = {60, 30, 15, 10, 5, 4, 3, 2, 1};

    private final JavaPlugin plugin;
    private final Map<UUID, Long> queueOrder = new LinkedHashMap<>();
    private final Map<UUID, RoleChoice> rolePreferences = new ConcurrentHashMap<>();
    private final Map<UUID, String> ratioVotes = new HashMap<>();
    private final Map<UUID, UUID> partyLeadersByMember = new HashMap<>();
    private final Map<UUID, Long> lastPartyDataRequest = new HashMap<>();
    private final Map<UUID, Integer> savedExperienceLevels = new HashMap<>();
    private final List<String> availableRatios;
    private final long countdownIntervalTicks;
    private long nextJoinOrder;
    private volatile LobbyState state = LobbyState.WAITING;
    private PrivateParty privateParty;
    private int secondsRemaining;
    private boolean manualCountdown;
    private boolean suppressAutomaticRestart;
    private BukkitTask countdownTask;

    public LobbyQueueManager(JavaPlugin plugin) {
        this.plugin = plugin;
        availableRatios = loadAvailableRatios();
        countdownIntervalTicks = 20L;
    }

    public LobbyState state() {
        return state;
    }

    public String statePlaceholder() {
        return state == LobbyState.STARTING ? "Starting" : "Waiting";
    }

    public String rolePlaceholder(UUID playerId) {
        return rolePreferences.getOrDefault(playerId, RoleChoice.RANDOM).label();
    }

    public RoleChoice roleChoice(UUID playerId) {
        return rolePreferences.getOrDefault(playerId, RoleChoice.RANDOM);
    }

    public int roleCount(RoleChoice choice) {
        return participants().stream()
                .filter(player -> roleChoice(player.getUniqueId()) == choice)
                .mapToInt(ignored -> 1)
                .sum();
    }

    public List<Player> participants() {
        pruneQueue();
        List<Player> players = new ArrayList<>();
        for (UUID playerId : queueOrder.keySet()) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !isEligible(player)) continue;
            if (privateParty != null && !isMemberOfReservedParty(playerId)) continue;
            players.add(player);
        }
        return List.copyOf(players);
    }

    public int playerCount() {
        return participants().size();
    }

    public int minPlayers() {
        return Math.max(2, plugin.getConfig().getInt("min-players", 2));
    }

    public int maxPlayers() {
        return Math.max(minPlayers(), plugin.getConfig().getInt("max-players", 16));
    }

    private int countdownSeconds() {
        return Math.max(1, Math.min(32767, plugin.getConfig().getInt("lobby-countdown-seconds", 60)));
    }

    public boolean isPrivateRound() {
        return privateParty != null;
    }

    public boolean isPartyLeader(Player player) {
        if (privateParty != null && privateParty.leaderId().equals(player.getUniqueId())) return true;
        return player.getUniqueId().equals(partyLeadersByMember.get(player.getUniqueId()));
    }

    public boolean canOpenSettings(Player player) {
        return player.hasPermission(ADMIN_PERMISSION) || isPartyLeader(player);
    }

    public boolean canVoteRatio(Player player) {
        UUID playerId = player.getUniqueId();
        return isPrivateRound() && player.hasPermission(VOTE_PERMISSION)
                && isEligible(player) && queueOrder.containsKey(playerId)
                && isMemberOfReservedParty(playerId);
    }

    public List<String> availableRatios() {
        return availableRatios;
    }

    public String ratioVoteFor(UUID playerId) {
        return ratioVotes.get(playerId);
    }

    public RatioVoteSummary ratioVoteSummary() {
        Map<String, Integer> counts = ratioVoteCounts();
        return new RatioVoteSummary(resolveDisplayedRatio(counts), Map.copyOf(counts));
    }

    public void setRoleChoice(Player player, RoleChoice choice) {
        if (!isEligible(player)) return;
        rolePreferences.put(player.getUniqueId(), choice);
    }

    public boolean castRatioVote(Player player, String option) {
        String normalized = normalizeRatio(option);
        if (!canVoteRatio(player) || normalized == null || !availableRatios.contains(normalized)) return false;
        ratioVotes.put(player.getUniqueId(), normalized);
        return true;
    }

    public void shutdown() {
        if (state == LobbyState.STARTING) stopCountdown(false);
        else if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
    }

    public void playerEnteredLobby(Player player) {
        if (!isEligible(player)) {
            removeFromQueue(player.getUniqueId());
            return;
        }
        if (!queueOrder.containsKey(player.getUniqueId())) {
            pruneQueue();
            if (queueOrder.size() >= maxPlayers()) {
                tell(player, "This waiting lobby is full.");
                return;
            }
            queueOrder.put(player.getUniqueId(), nextJoinOrder++);
        }
        if (state == LobbyState.STARTING) saveExperienceLevel(player);
        updateQueueState();
    }

    public void playerLeftLobby(Player player) {
        removeFromQueue(player.getUniqueId());
        updateQueueState();
    }

    public void playerQuit(UUID playerId) {
        removeFromQueue(playerId);
        partyLeadersByMember.remove(playerId);
        lastPartyDataRequest.remove(playerId);
        updateQueueState();
    }

    public void requestPartyData(Player player) {
        long now = System.currentTimeMillis();
        Long previous = lastPartyDataRequest.get(player.getUniqueId());
        if (previous != null && now - previous < 5_000L) return;
        lastPartyDataRequest.put(player.getUniqueId(), now);
        sendCore(player, "PARTY_DATA_REQUEST", player.getUniqueId().toString());
    }

    public void handlePartyReservation(List<String> values) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Party reservations must be handled on the main thread.");
        if (values.size() != 3 && values.size() != 2) {
            plugin.getLogger().warning("Core sent PARTY_RESERVE_PRIVATE with an invalid field count.");
            return;
        }
        String enabledValue = values.get(0);
        if (!enabledValue.equalsIgnoreCase("true") && !enabledValue.equalsIgnoreCase("false")) {
            plugin.getLogger().warning("Core sent PARTY_RESERVE_PRIVATE with an invalid enabled value.");
            return;
        }
        UUID partyId;
        UUID leaderId;
        try {
            if (values.size() == 2) {
                leaderId = UUID.fromString(values.get(1));
                partyId = leaderId;
            } else {
                partyId = UUID.fromString(values.get(1));
                leaderId = UUID.fromString(values.get(2));
            }
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Core sent PARTY_RESERVE_PRIVATE with an invalid party or leader UUID.");
            return;
        }

        if (Boolean.parseBoolean(enabledValue)) {
            if (privateParty != null && !privateParty.partyId().equals(partyId)) {
                plugin.getLogger().warning("Ignoring a second private-party reservation for this Manhunt server.");
                return;
            }
            if (privateParty != null && !privateParty.leaderId().equals(leaderId)) {
                UUID previousLeader = privateParty.leaderId();
                partyLeadersByMember.replaceAll((memberId, currentLeader) ->
                        currentLeader.equals(previousLeader) ? leaderId : currentLeader);
            }
            privateParty = new PrivateParty(partyId, leaderId);
            if (state == LobbyState.STARTING && !manualCountdown) cancelCountdown(false);
            return;
        }

        if (privateParty != null && privateParty.partyId().equals(partyId)) {
            privateParty = null;
            suppressAutomaticRestart = false;
            updateQueueState();
        }
    }

    public void handlePartyDataResponse(List<String> values) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Party data must be handled on the main thread.");
        if (values.size() != 5) {
            plugin.getLogger().warning("Core sent PARTY_DATA_RESPONSE with an invalid field count.");
            return;
        }
        UUID viewerId;
        try {
            viewerId = UUID.fromString(values.get(0));
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Core sent PARTY_DATA_RESPONSE with an invalid viewer UUID.");
            return;
        }
        Player viewer = Bukkit.getPlayer(viewerId);
        if (viewer == null || !viewer.isOnline() || !viewer.getName().equals(values.get(1))) return;
        String leaderValue = values.get(2);
        if (!values.get(3).equalsIgnoreCase("true") && !values.get(3).equalsIgnoreCase("false")) {
            plugin.getLogger().warning("Core sent PARTY_DATA_RESPONSE with an invalid privateMode value.");
            return;
        }
        if (leaderValue.isEmpty()) {
            UUID previousLeader = partyLeadersByMember.get(viewerId);
            if (viewerId.equals(previousLeader)) {
                partyLeadersByMember.entrySet().removeIf(entry -> entry.getValue().equals(viewerId));
            } else {
                partyLeadersByMember.remove(viewerId);
            }
            updateQueueState();
            return;
        }

        UUID leaderId;
        try {
            leaderId = UUID.fromString(leaderValue);
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Core sent PARTY_DATA_RESPONSE with an invalid leader UUID.");
            return;
        }
        List<UUID> members = new ArrayList<>();
        if (!values.get(4).isBlank()) {
            try {
                for (String value : values.get(4).split(",")) members.add(UUID.fromString(value));
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().warning("Core sent PARTY_DATA_RESPONSE with an invalid member UUID.");
                return;
            }
        }
        if (!members.contains(viewerId)) {
            plugin.getLogger().warning("Core sent PARTY_DATA_RESPONSE without its viewer in the party member list.");
            return;
        }
        UUID previousLeader = partyLeadersByMember.get(viewerId);
        if (viewerId.equals(previousLeader) && !previousLeader.equals(leaderId)) {
            partyLeadersByMember.entrySet().removeIf(entry -> entry.getValue().equals(previousLeader));
        }
        for (UUID memberId : members) partyLeadersByMember.put(memberId, leaderId);
        updateQueueState();
    }

    public boolean startManually(Player requester) {
        if (requester != null) {
            boolean authorized = requester.hasPermission(ADMIN_PERMISSION) || isPartyLeader(requester);
            if (!authorized) {
                tell(requester, "Only a party leader or Manhunt admin can start this round.");
                return false;
            }
            if (!requester.getWorld().getName().equalsIgnoreCase(WAITING_LOBBY)) {
                tell(requester, "You must be in waiting_lobby to start this round.");
                return false;
            }
        }
        if (playerCount() < minPlayers()) {
            if (requester != null) tell(requester, "At least " + minPlayers() + " players are required to start.");
            return false;
        }
        if (state == LobbyState.STARTING) {
            manualCountdown = true;
            if (secondsRemaining > 5) {
                secondsRemaining = 5;
                updateCountdownHud();
                announceCountdown(secondsRemaining);
            }
            return true;
        }
        beginCountdown(5, true);
        return true;
    }

    public boolean togglePrivateMode(Player player) {
        if (!isPartyLeader(player)) {
            tell(player, "Only your party leader can change the lobby privacy.");
            return false;
        }
        sendCore(player, "PARTY_ACTION", "private");
        return true;
    }

    public String currentRatioLabel() {
        return ratioVoteSummary().option();
    }

    private void updateQueueState() {
        int count = playerCount();
        if (count < minPlayers()) {
            if (state == LobbyState.STARTING) cancelCountdown(true);
            suppressAutomaticRestart = false;
            return;
        }
        if (!isPrivateRound() && !suppressAutomaticRestart && state == LobbyState.WAITING) {
            beginCountdown(countdownSeconds(), false);
        }
    }

    private void beginCountdown(int seconds, boolean manual) {
        if (playerCount() < minPlayers()) return;
        state = LobbyState.STARTING;
        manualCountdown = manual;
        secondsRemaining = Math.max(1, seconds);
        savedExperienceLevels.clear();
        for (Player player : lobbyWorldPlayers()) saveExperienceLevel(player);
        announceCountdown(secondsRemaining);
        updateCountdownHud();
        countdownTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickCountdown,
                countdownIntervalTicks, countdownIntervalTicks);
    }

    private void tickCountdown() {
        if (state != LobbyState.STARTING) return;
        if (playerCount() < minPlayers()) {
            cancelCountdown(true);
            return;
        }
        secondsRemaining--;
        if (isAnnouncementSecond(secondsRemaining)) announceCountdown(secondsRemaining);
        updateCountdownHud();
        if (secondsRemaining <= 0) completeTestCountdown();
    }

    private boolean isAnnouncementSecond(int seconds) {
        for (int announcement : ANNOUNCEMENT_SECONDS) {
            if (announcement == seconds) return true;
        }
        return false;
    }

    private void completeTestCountdown() {
        RoleAssignments assignments = assignRoles(participants());
        String runners = displayNames(assignments.speedrunners());
        String hunters = displayNames(assignments.hunters());
        broadcast("<#FF55FF>[Test Mode]</#FF55FF> Match would start now: "
                + "<green>Speedrunner:</green> <white>" + runners + "</white>; "
                + "<red>Hunter:</red> <white>" + hunters + "</white> "
                + "<dark_gray>(" + assignments.ratio() + ")");
        suppressAutomaticRestart = !isPrivateRound() && playerCount() >= minPlayers();
        stopCountdown(false);
    }

    private RoleAssignments assignRoles(List<Player> players) {
        String ratio = resolveFinalRatio();
        int speedrunnerCount = speedrunnerCount(players.size(), ratio);
        List<Player> requestedSpeedrunners = new ArrayList<>();
        List<Player> requestedHunters = new ArrayList<>();
        List<Player> randomPlayers = new ArrayList<>();
        for (Player player : players) {
            switch (roleChoice(player.getUniqueId())) {
                case SPEEDRUNNER -> requestedSpeedrunners.add(player);
                case HUNTER -> requestedHunters.add(player);
                case RANDOM -> randomPlayers.add(player);
            }
        }
        Collections.shuffle(requestedSpeedrunners);
        Collections.shuffle(randomPlayers);
        Collections.shuffle(requestedHunters);
        List<Player> assignedSpeedrunners = new ArrayList<>();
        fillSlots(assignedSpeedrunners, requestedSpeedrunners, speedrunnerCount);
        fillSlots(assignedSpeedrunners, randomPlayers, speedrunnerCount);
        fillSlots(assignedSpeedrunners, requestedHunters, speedrunnerCount);
        Set<UUID> runnerIds = assignedSpeedrunners.stream().map(Player::getUniqueId)
                .collect(java.util.stream.Collectors.toSet());
        List<Player> assignedHunters = players.stream()
                .filter(player -> !runnerIds.contains(player.getUniqueId()))
                .toList();
        return new RoleAssignments(List.copyOf(assignedSpeedrunners), assignedHunters, ratio);
    }

    private void fillSlots(List<Player> target, List<Player> candidates, int targetSize) {
        for (Player candidate : candidates) {
            if (target.size() >= targetSize) return;
            target.add(candidate);
        }
    }

    private int speedrunnerCount(int players, String ratio) {
        if (players <= 1) return players;
        int count;
        String normalized = normalizeRatio(ratio);
        if (normalized != null && normalized.equalsIgnoreCase("1vX")) {
            count = 1;
        } else if (normalized != null && normalized.contains(":")) {
            String[] parts = normalized.split(":");
            count = (int) Math.round(players * (Integer.parseInt(parts[0]) / 100.0));
        } else {
            count = (int) Math.round(players * configuredDefaultRatio());
        }
        return Math.max(1, Math.min(players - 1, count));
    }

    private String resolveFinalRatio() {
        if (!isPrivateRound()) return defaultRatioLabel();
        Map<String, Integer> counts = ratioVoteCounts();
        int highest = counts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        if (highest == 0) return defaultRatioLabel();
        List<String> tied = counts.entrySet().stream()
                .filter(entry -> entry.getValue() == highest)
                .map(Map.Entry::getKey)
                .toList();
        return tied.get(ThreadLocalRandom.current().nextInt(tied.size()));
    }

    private String resolveDisplayedRatio(Map<String, Integer> counts) {
        int highest = counts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        if (highest == 0) return defaultRatioLabel();
        List<String> tied = counts.entrySet().stream()
                .filter(entry -> entry.getValue() == highest)
                .map(Map.Entry::getKey)
                .toList();
        String defaultRatio = defaultRatioLabel();
        if (tied.contains(defaultRatio)) return defaultRatio;
        return tied.getFirst();
    }

    private Map<String, Integer> ratioVoteCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String ratio : availableRatios) counts.put(ratio, 0);
        Map<UUID, Player> eligibleVoters = new HashMap<>();
        for (Player player : participants()) eligibleVoters.put(player.getUniqueId(), player);
        ratioVotes.forEach((voter, ratio) -> {
            Player player = eligibleVoters.get(voter);
            if (player != null && player.hasPermission(VOTE_PERMISSION) && counts.containsKey(ratio)) {
                counts.computeIfPresent(ratio, (ignored, count) -> count + 1);
            }
        });
        return counts;
    }

    private String defaultRatioLabel() {
        int speedrunnerPercent = (int) Math.round(configuredDefaultRatio() * 100.0);
        speedrunnerPercent = Math.max(1, Math.min(99, speedrunnerPercent));
        return speedrunnerPercent + ":" + (100 - speedrunnerPercent);
    }

    private double configuredDefaultRatio() {
        double ratio = plugin.getConfig().getDouble("default-speedrunner-ratio", 0.30);
        if (!Double.isFinite(ratio)) return 0.30;
        return Math.max(0.01, Math.min(0.99, ratio));
    }

    private List<String> loadAvailableRatios() {
        List<String> ratios = plugin.getConfig().getStringList("available-ratios").stream()
                .map(this::normalizeRatio)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return ratios.isEmpty() ? List.of("1vX", "20:80", "30:70", "50:50") : ratios;
    }

    private String normalizeRatio(String ratio) {
        if (ratio == null) return null;
        String value = ratio.trim().toUpperCase(Locale.ROOT);
        if (value.equals("1VX")) return "1vX";
        String[] parts = value.split(":");
        if (parts.length != 2) return null;
        try {
            int speedrunners = Integer.parseInt(parts[0]);
            int hunters = Integer.parseInt(parts[1]);
            if (speedrunners < 1 || hunters < 1 || speedrunners + hunters != 100) return null;
            return speedrunners + ":" + hunters;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private List<Player> lobbyWorldPlayers() {
        World world = Bukkit.getWorld(WAITING_LOBBY);
        return world == null ? List.of() : List.copyOf(world.getPlayers());
    }

    private String displayNames(List<Player> players) {
        if (players.isEmpty()) return "none";
        return players.stream().map(player -> MINI_MESSAGE.escapeTags(player.getName()))
                .sorted(String.CASE_INSENSITIVE_ORDER).collect(java.util.stream.Collectors.joining(", "));
    }

    private void announceCountdown(int seconds) {
        String unit = seconds == 1 ? "second" : "seconds";
        broadcast("<yellow>The round starts in <white>" + seconds + " " + unit
                + "</white>. <gray>(" + playerCount() + "/" + maxPlayers() + ")");
        for (Player player : lobbyWorldPlayers()) {
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f,
                    seconds <= 5 ? 1.6f : 1.0f);
        }
    }

    private void updateCountdownHud() {
        for (Player player : lobbyWorldPlayers()) {
            saveExperienceLevel(player);
            player.setLevel(Math.max(0, secondsRemaining));
            player.sendActionBar(MINI_MESSAGE.deserialize("<yellow>Starting in <white>" + secondsRemaining
                    + "s <dark_gray>┃ <white>" + playerCount() + "/" + maxPlayers()
                    + " <dark_gray>┃ <gray>Role: <white>" + rolePlaceholder(player.getUniqueId())));
        }
    }

    private void saveExperienceLevel(Player player) {
        savedExperienceLevels.putIfAbsent(player.getUniqueId(), player.getLevel());
    }

    private void cancelCountdown(boolean notify) {
        if (state != LobbyState.STARTING) return;
        stopCountdown(notify);
    }

    private void stopCountdown(boolean notify) {
        if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
        state = LobbyState.WAITING;
        secondsRemaining = 0;
        manualCountdown = false;
        for (Player player : lobbyWorldPlayers()) {
            Integer savedLevel = savedExperienceLevels.remove(player.getUniqueId());
            if (savedLevel != null) player.setLevel(savedLevel);
            player.sendActionBar(MINI_MESSAGE.deserialize(""));
        }
        savedExperienceLevels.clear();
        if (notify) broadcast("<gray>The countdown was cancelled because too few players remain.");
    }

    private void broadcast(String message) {
        for (Player player : lobbyWorldPlayers()) {
            player.sendMessage(MINI_MESSAGE.deserialize(PREFIX + message));
        }
    }

    private void tell(Player player, String message) {
        player.sendMessage(MINI_MESSAGE.deserialize(PREFIX + message));
    }

    private void removeFromQueue(UUID playerId) {
        queueOrder.remove(playerId);
        ratioVotes.remove(playerId);
        if (countdownTask != null && state == LobbyState.STARTING) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null) {
                Integer savedLevel = savedExperienceLevels.remove(playerId);
                if (savedLevel != null) player.setLevel(savedLevel);
            }
        }
    }

    private void pruneQueue() {
        queueOrder.keySet().removeIf(playerId -> {
            Player player = Bukkit.getPlayer(playerId);
            return player == null || !isEligible(player);
        });
    }

    private boolean isEligible(Player player) {
        return player != null && player.isOnline()
                && player.getWorld().getName().equalsIgnoreCase(WAITING_LOBBY)
                && player.getGameMode() != GameMode.CREATIVE
                && player.getGameMode() != GameMode.SPECTATOR;
    }

    private boolean isMemberOfReservedParty(UUID playerId) {
        return privateParty != null && (privateParty.leaderId().equals(playerId)
                || privateParty.leaderId().equals(partyLeadersByMember.get(playerId)));
    }

    private void sendCore(Player player, String action, String... values) {
        if (!player.isOnline()) return;
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeUTF(action);
            output.writeInt(values.length);
            for (String value : values) output.writeUTF(value);
            player.sendPluginMessage(plugin, CORE_CHANNEL, bytes.toByteArray());
        } catch (IOException exception) {
            plugin.getLogger().log(Level.WARNING, "Could not send " + action + " to VoiceNation-Core.", exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            plugin.getLogger().log(Level.FINE, "Could not send " + action + " after player disconnect.", exception);
        }
    }
}
