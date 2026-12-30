package com.voicenation.manhunt.managers;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import net.kyori.adventure.text.minimessage.MiniMessage;
import com.voicenation.manhunt.VoiceNationManhunt;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public final class LobbyQueueManager {
    public enum LobbyState { WAITING, STARTING }
    public enum MatchMode { PUBLIC, PRIVATE_PARTY, PARTY_BATTLE }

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

    public record VoteSummary<T>(T option, Map<T, Integer> counts) {}

    private record PrivateParty(UUID partyId, UUID leaderId) {}
    private record RoleAssignments(List<Player> speedrunners, List<Player> hunters,
                                   MatchSettings.RatioOption ratio) {}
    private record ExperienceSnapshot(int level, float progress) {}

    private static final String CORE_CHANNEL = "voicenation:main";
    private static final String WAITING_LOBBY = "waiting_lobby";
    private static final String ADMIN_PERMISSION = "voicenation.manhunt.admin";
    private static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final int DEFAULT_COUNTDOWN_SECONDS = 60;
    private static final int MAX_COUNTDOWN_SECONDS = 180;
    private static final int[] ANNOUNCEMENT_SECONDS = {30, 10, 5, 4, 3, 2, 1};

    private final VoiceNationManhunt plugin;
    private final Map<UUID, Long> queueOrder = new LinkedHashMap<>();
    private final Map<UUID, RoleChoice> rolePreferences = new ConcurrentHashMap<>();
    private final Map<UUID, MatchSettings.RatioOption> ratioVotes = new HashMap<>();
    private final Map<UUID, MatchSettings.HeadstartOption> headstartVotes = new HashMap<>();
    private final Map<UUID, MatchSettings.RunnerDeathMode> runnerDeathVotes = new HashMap<>();
    private final Map<UUID, MatchSettings.PortalTrackingMode> portalTrackingVotes = new HashMap<>();
    private final Map<UUID, String> roleOrderOverrides = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> partyLeadersByMember = new HashMap<>();
    private final Map<UUID, Long> lastPartyDataRequest = new HashMap<>();
    private final Set<UUID> partyDataKnown = ConcurrentHashMap.newKeySet();
    private final Map<UUID, ExperienceSnapshot> savedExperience = new HashMap<>();
    private final List<MatchSettings.RatioOption> ratioOptions = List.of(MatchSettings.RatioOption.values());
    private final long countdownIntervalTicks;
    private long nextJoinOrder;
    private volatile LobbyState state = LobbyState.WAITING;
    private MatchMode matchMode = MatchMode.PUBLIC;
    private MatchSettings matchSettings = new MatchSettings();
    private PrivateParty privateParty;
    private int secondsRemaining;
    private int maxCountdown;
    private boolean manualCountdown;
    private boolean suppressAutomaticRestart;
    private boolean autoStart = true;
    private BukkitTask countdownTask;

    public LobbyQueueManager(VoiceNationManhunt plugin) {
        this.plugin = plugin;
        countdownIntervalTicks = 20L;
    }

    public LobbyState state() {
        return state;
    }

    public String statePlaceholder() {
        return state == LobbyState.STARTING ? "Starting" : "Waiting";
    }

    public MatchMode matchMode() {
        return matchMode;
    }

    public int secondsRemaining() {
        return secondsRemaining;
    }

    public String rolePlaceholder(UUID playerId) {
        return rolePreferences.getOrDefault(playerId, RoleChoice.RANDOM).label();
    }

    public String roleOrderPlaceholder(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.getGameMode() == GameMode.SPECTATOR) return "3";
        return roleOrderOverrides.getOrDefault(playerId, "4");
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
        return Math.max(1, plugin.getConfig().getInt("lobby-countdown-seconds", DEFAULT_COUNTDOWN_SECONDS));
    }

    public boolean isPrivateRound() {
        return matchMode == MatchMode.PRIVATE_PARTY;
    }

    public boolean isPartyLeader(Player player) {
        if (privateParty != null && privateParty.leaderId().equals(player.getUniqueId())) return true;
        return player.getUniqueId().equals(partyLeadersByMember.get(player.getUniqueId()));
    }

    public boolean canOpenSettings(Player player) {
        return matchMode != MatchMode.PUBLIC && isPartyLeader(player);
    }

    public boolean isPartyRound() {
        return matchMode != MatchMode.PUBLIC;
    }

    public boolean canVoteSettings(Player player) {
        return matchMode == MatchMode.PUBLIC && isEligible(player)
                && queueOrder.containsKey(player.getUniqueId());
    }

    public boolean autoStartEnabled() {
        return autoStart;
    }

    public boolean setAutoStart(Player requester, boolean enabled) {
        if (!isAuthorizedController(requester)) {
            tell(requester, "Only a party leader or Manhunt admin can change Auto-Start.");
            return false;
        }
        if (!requester.getWorld().getName().equalsIgnoreCase(WAITING_LOBBY)) {
            tell(requester, "You must be in waiting_lobby to change Auto-Start.");
            return false;
        }

        autoStart = enabled;
        if (!autoStart) {
            if (state == LobbyState.STARTING) cancelCountdown();
        } else {
            suppressAutomaticRestart = false;
            updateQueueState();
        }
        return true;
    }

    public List<MatchSettings.RatioOption> ratioOptions() {
        return ratioOptions;
    }

    public MatchSettings.RatioOption ratioVoteFor(UUID playerId) {
        return ratioVotes.get(playerId);
    }

    public MatchSettings.HeadstartOption headstartVoteFor(UUID playerId) {
        return headstartVotes.get(playerId);
    }

    public MatchSettings.RunnerDeathMode runnerDeathVoteFor(UUID playerId) {
        return runnerDeathVotes.get(playerId);
    }

    public MatchSettings.PortalTrackingMode portalTrackingVoteFor(UUID playerId) {
        return portalTrackingVotes.get(playerId);
    }

    public VoteSummary<MatchSettings.RatioOption> ratioVoteSummary() {
        Map<MatchSettings.RatioOption, Integer> counts = ratioVoteCounts();
        return new VoteSummary<>(matchMode == MatchMode.PUBLIC
                ? resolveVote(counts, MatchSettings.DEFAULT_RATIO) : matchSettings.ratio(), Map.copyOf(counts));
    }

    public VoteSummary<MatchSettings.HeadstartOption> headstartVoteSummary() {
        Map<MatchSettings.HeadstartOption, Integer> counts = voteCounts(
                List.of(MatchSettings.HeadstartOption.values()), headstartVotes);
        return new VoteSummary<>(matchMode == MatchMode.PUBLIC
                ? resolveVote(counts, MatchSettings.DEFAULT_HEADSTART) : matchSettings.headstart(), Map.copyOf(counts));
    }

    public VoteSummary<MatchSettings.RunnerDeathMode> runnerDeathVoteSummary() {
        Map<MatchSettings.RunnerDeathMode, Integer> counts = voteCounts(
                List.of(MatchSettings.RunnerDeathMode.values()), runnerDeathVotes);
        return new VoteSummary<>(matchMode == MatchMode.PUBLIC
                ? resolveVote(counts, MatchSettings.DEFAULT_RUNNER_DEATH_MODE)
                : matchSettings.runnerDeathMode(), Map.copyOf(counts));
    }

    public VoteSummary<MatchSettings.PortalTrackingMode> portalTrackingVoteSummary() {
        Map<MatchSettings.PortalTrackingMode, Integer> counts = voteCounts(
                List.of(MatchSettings.PortalTrackingMode.values()), portalTrackingVotes);
        return new VoteSummary<>(matchMode == MatchMode.PUBLIC
                ? resolveVote(counts, MatchSettings.DEFAULT_PORTAL_TRACKING_MODE)
                : matchSettings.portalTrackingMode(), Map.copyOf(counts));
    }

    public boolean setRoleChoice(Player player, RoleChoice choice) {
        UUID playerId = player.getUniqueId();
        if (!isEligible(player) || !queueOrder.containsKey(playerId)
                || privateParty != null && !isMemberOfReservedParty(playerId)
                || choice == null) return false;
        rolePreferences.put(playerId, choice);
        return true;
    }

    public boolean setRatio(Player player, MatchSettings.RatioOption option) {
        if (option == null || !canChangeMatchSettings(player)) return false;
        if (matchMode == MatchMode.PUBLIC) {
            ratioVotes.put(player.getUniqueId(), option);
            return true;
        }
        matchSettings.setRatio(option);
        return true;
    }

    public boolean setHeadstart(Player player, MatchSettings.HeadstartOption option) {
        if (option == null || !canChangeMatchSettings(player)) return false;
        if (matchMode == MatchMode.PUBLIC) headstartVotes.put(player.getUniqueId(), option);
        else matchSettings.setHeadstart(option);
        return true;
    }

    public boolean setRunnerDeathMode(Player player, MatchSettings.RunnerDeathMode option) {
        if (option == null || !canChangeMatchSettings(player)) return false;
        if (matchMode == MatchMode.PUBLIC) runnerDeathVotes.put(player.getUniqueId(), option);
        else matchSettings.setRunnerDeathMode(option);
        return true;
    }

    public boolean setPortalTrackingMode(Player player, MatchSettings.PortalTrackingMode option) {
        if (option == null || !canChangeMatchSettings(player)) return false;
        if (matchMode == MatchMode.PUBLIC) portalTrackingVotes.put(player.getUniqueId(), option);
        else matchSettings.setPortalTrackingMode(option);
        return true;
    }

    private boolean canChangeMatchSettings(Player player) {
        if (matchMode == MatchMode.PUBLIC) return canVoteSettings(player);
        return canOpenSettings(player) && isEligible(player) && queueOrder.containsKey(player.getUniqueId());
    }

    private void resetMatchSettings() {
        matchSettings = new MatchSettings();
        ratioVotes.clear();
        headstartVotes.clear();
        runnerDeathVotes.clear();
        portalTrackingVotes.clear();
        roleOrderOverrides.clear();
    }

    public void shutdown() {
        if (state == LobbyState.STARTING) stopCountdown();
        else if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
    }

    public boolean playerEnteredLobby(Player player) {
        if (!isEligible(player)) {
            removeFromQueue(player.getUniqueId());
            return false;
        }
        UUID playerId = player.getUniqueId();
        if (matchMode != MatchMode.PUBLIC && !player.hasPermission(ADMIN_PERMISSION)
                && !isMemberOfReservedParty(playerId)) {
            if (!partyDataKnown.contains(playerId)) {
                requestPartyData(player);
                return false;
            }
            rejectLobbyEntry(player);
            return false;
        }
        if (!queueOrder.containsKey(playerId)) {
            pruneQueue();
            if (playerCount() >= maxPlayers()) {
                rejectLobbyEntry(player);
                return false;
            }
            queueOrder.put(playerId, nextJoinOrder++);
            publishServerStatus();
        }
        if (state == LobbyState.STARTING) saveExperience(player);
        updateQueueState();
        return true;
    }

    public void playerLeftLobby(Player player) {
        removeFromQueue(player.getUniqueId());
        updateQueueState();
        publishServerStatus();
    }

    public void playerQuit(UUID playerId) {
        removeFromQueue(playerId);
        partyLeadersByMember.remove(playerId);
        lastPartyDataRequest.remove(playerId);
        partyDataKnown.remove(playerId);
        updateQueueState();
        publishServerStatus();
    }

    public void requestPartyData(Player player) {
        long now = System.currentTimeMillis();
        Long previous = lastPartyDataRequest.get(player.getUniqueId());
        if (previous != null && now - previous < 5_000L) return;
        lastPartyDataRequest.put(player.getUniqueId(), now);
        sendCore(player, "PARTY_DATA_REQUEST", player.getUniqueId().toString());
    }

    public void refreshPartyData(Player player) {
        UUID playerId = player.getUniqueId();
        UUID previousLeader = partyLeadersByMember.remove(playerId);
        if (playerId.equals(previousLeader)) {
            partyLeadersByMember.entrySet().removeIf(entry -> entry.getValue().equals(previousLeader));
        }
        partyDataKnown.remove(playerId);
        lastPartyDataRequest.remove(playerId);
        requestPartyData(player);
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
            boolean newPartyMatch = privateParty == null || !privateParty.partyId().equals(partyId);
            if (newPartyMatch) {
                autoStart = true;
                suppressAutomaticRestart = false;
            }
            if (newPartyMatch || matchMode == MatchMode.PUBLIC) resetMatchSettings();
            privateParty = new PrivateParty(partyId, leaderId);
            matchMode = MatchMode.PRIVATE_PARTY;
            if (!autoStart && state == LobbyState.STARTING && !manualCountdown) cancelCountdown();
            publishServerStatus();
            redirectNonPartyPlayers();
            updateQueueState();
            return;
        }

        if (privateParty != null && privateParty.partyId().equals(partyId)) {
            privateParty = null;
            matchMode = MatchMode.PUBLIC;
            resetMatchSettings();
            autoStart = true;
            suppressAutomaticRestart = false;
            updateQueueState();
            publishServerStatus();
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
            partyDataKnown.add(viewerId);
            UUID previousLeader = partyLeadersByMember.get(viewerId);
            if (viewerId.equals(previousLeader)) {
                partyLeadersByMember.entrySet().removeIf(entry -> entry.getValue().equals(viewerId));
            } else {
                partyLeadersByMember.remove(viewerId);
            }
            playerEnteredLobby(viewer);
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
        partyDataKnown.add(viewerId);
        playerEnteredLobby(viewer);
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
                announceIfMilestone(secondsRemaining);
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

    public boolean extendCountdown(Player requester) {
        if (!isAuthorizedController(requester)) {
            tell(requester, "Only a party leader or Manhunt admin can extend the countdown.");
            return false;
        }
        if (!requester.getWorld().getName().equalsIgnoreCase(WAITING_LOBBY)) {
            tell(requester, "You must be in waiting_lobby to extend the countdown.");
            return false;
        }
        if (state != LobbyState.STARTING) {
            tell(requester, "There is no active countdown to extend.");
            return false;
        }
        int previous = secondsRemaining;
        if (previous >= MAX_COUNTDOWN_SECONDS) {
            tell(requester, "The countdown is already at its 180-second maximum.");
            return false;
        }
        secondsRemaining = Math.min(MAX_COUNTDOWN_SECONDS, secondsRemaining + 15);
        maxCountdown = Math.max(maxCountdown, secondsRemaining);
        updateCountdownHud();
        announceIfMilestone(secondsRemaining);
        return true;
    }

    public boolean isAuthorizedController(Player player) {
        return player.hasPermission(ADMIN_PERMISSION) || isPartyLeader(player);
    }

    public String currentRatioLabel() {
        return ratioVoteSummary().option().label();
    }

    private void updateQueueState() {
        int count = playerCount();
        if (count < minPlayers()) {
            if (state == LobbyState.STARTING) cancelCountdown();
            suppressAutomaticRestart = false;
            return;
        }
        if (autoStart && !suppressAutomaticRestart && state == LobbyState.WAITING) {
            beginCountdown(countdownSeconds(), false);
        }
    }

    private void beginCountdown(int seconds, boolean manual) {
        if (playerCount() < minPlayers()) return;
        state = LobbyState.STARTING;
        manualCountdown = manual;
        secondsRemaining = Math.max(1, seconds);
        maxCountdown = secondsRemaining;
        savedExperience.clear();
        for (Player player : participants()) saveExperience(player);
        announceIfMilestone(secondsRemaining);
        updateCountdownHud();
        countdownTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickCountdown,
                countdownIntervalTicks, countdownIntervalTicks);
    }

    private void tickCountdown() {
        if (state != LobbyState.STARTING) return;
        if (playerCount() < minPlayers()) {
            cancelCountdown();
            return;
        }
        secondsRemaining--;
        announceIfMilestone(secondsRemaining);
        updateCountdownHud();
        if (secondsRemaining <= 0) completeTestCountdown();
    }

    private boolean isAnnouncementSecond(int seconds) {
        for (int announcement : ANNOUNCEMENT_SECONDS) {
            if (announcement == seconds) return true;
        }
        return false;
    }

    private void announceIfMilestone(int seconds) {
        if (isAnnouncementSecond(seconds)) announceCountdown(seconds);
    }

    private void completeTestCountdown() {
        VoteSummary<MatchSettings.RatioOption> ratio = ratioVoteSummary();
        VoteSummary<MatchSettings.HeadstartOption> headstart = headstartVoteSummary();
        VoteSummary<MatchSettings.RunnerDeathMode> deathMode = runnerDeathVoteSummary();
        VoteSummary<MatchSettings.PortalTrackingMode> portals = portalTrackingVoteSummary();
        matchSettings.setRatio(ratio.option());
        matchSettings.setHeadstart(headstart.option());
        matchSettings.setRunnerDeathMode(deathMode.option());
        matchSettings.setPortalTrackingMode(portals.option());
        RoleAssignments assignments = assignRoles(participants());
        roleOrderOverrides.clear();
        assignments.speedrunners().forEach(player -> roleOrderOverrides.put(player.getUniqueId(), "1"));
        assignments.hunters().forEach(player -> roleOrderOverrides.put(player.getUniqueId(), "2"));
        String runners = displayNames(assignments.speedrunners());
        String hunters = displayNames(assignments.hunters());
        broadcast("<#FF55FF>[Test Mode]</#FF55FF> Match would start now: "
                + "<green>Speedrunner:</green> <white>" + runners + "</white>; "
                + "<red>Hunter:</red> <white>" + hunters + "</white> "
                + "<dark_gray>(" + assignments.ratio().label() + "). "
                + "<aqua>Settings:</aqua> <white>Headstart " + headstart.option().label()
                + ", runner death " + deathMode.option().label()
                + ", portal tracking " + portals.option().label() + "</white>");
        autoStart = true;
        suppressAutomaticRestart = playerCount() >= minPlayers();
        stopCountdown();
    }

    private RoleAssignments assignRoles(List<Player> players) {
        MatchSettings.RatioOption ratio = ratioVoteSummary().option();
        int speedrunnerCount = ratio.speedrunnerCount(players.size());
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

    private Map<MatchSettings.RatioOption, Integer> ratioVoteCounts() {
        return voteCounts(ratioOptions, ratioVotes);
    }

    private <T> Map<T, Integer> voteCounts(List<T> options, Map<UUID, T> votes) {
        Map<T, Integer> counts = new LinkedHashMap<>();
        for (T option : options) counts.put(option, 0);
        if (matchMode != MatchMode.PUBLIC) return counts;
        Map<UUID, Player> eligibleVoters = new HashMap<>();
        for (Player player : participants()) eligibleVoters.put(player.getUniqueId(), player);
        votes.forEach((voter, option) -> {
            Player player = eligibleVoters.get(voter);
            if (player != null && canVoteSettings(player) && counts.containsKey(option)) {
                counts.computeIfPresent(option, (ignored, count) -> count + 1);
            }
        });
        return counts;
    }

    private <T> T resolveVote(Map<T, Integer> counts, T defaultOption) {
        int highest = counts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        if (highest == 0) return defaultOption;
        List<T> tied = counts.entrySet().stream()
                .filter(entry -> entry.getValue() == highest)
                .map(Map.Entry::getKey)
                .toList();
        return tied.size() == 1 ? tied.getFirst() : defaultOption;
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
        for (Player player : participants()) {
            saveExperience(player);
            player.setLevel(secondsRemaining);
            player.setExp(Math.max(0f, Math.min(1f,
                    secondsRemaining / (float) Math.max(1, maxCountdown))));
        }
    }

    private void saveExperience(Player player) {
        savedExperience.putIfAbsent(player.getUniqueId(),
                new ExperienceSnapshot(player.getLevel(), player.getExp()));
    }

    private void cancelCountdown() {
        if (state != LobbyState.STARTING) return;
        stopCountdown();
    }

    private void stopCountdown() {
        if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
        state = LobbyState.WAITING;
        secondsRemaining = 0;
        maxCountdown = 0;
        manualCountdown = false;
        for (Map.Entry<UUID, ExperienceSnapshot> entry : savedExperience.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.isOnline()) {
                player.setLevel(entry.getValue().level());
                player.setExp(entry.getValue().progress());
            }
        }
        savedExperience.clear();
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
        headstartVotes.remove(playerId);
        runnerDeathVotes.remove(playerId);
        portalTrackingVotes.remove(playerId);
        roleOrderOverrides.remove(playerId);
        if (countdownTask != null && state == LobbyState.STARTING) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null) {
                ExperienceSnapshot snapshot = savedExperience.remove(playerId);
                if (snapshot != null) {
                    player.setLevel(snapshot.level());
                    player.setExp(snapshot.progress());
                }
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

    private void rejectLobbyEntry(Player player) {
        player.sendMessage(MINI_MESSAGE.deserialize(
                "<red>This Manhunt server is full or reserved for a private party.</red>"));
        queueOrder.remove(player.getUniqueId());
        updateQueueState();
        publishServerStatus();
        sendCore(player, "MANHUNT_ROUTE_REQUEST");
    }

    private void redirectNonPartyPlayers() {
        for (Player player : lobbyWorldPlayers()) {
            UUID playerId = player.getUniqueId();
            if (player.hasPermission(ADMIN_PERMISSION) || isMemberOfReservedParty(playerId)) continue;
            partyDataKnown.remove(playerId);
            partyLeadersByMember.remove(playerId);
            lastPartyDataRequest.remove(playerId);
            requestPartyData(player);
        }
        updateQueueState();
        publishServerStatus();
    }

    private void publishServerStatus() {
        int queuedPlayers = playerCount();
        int capacity = maxPlayers();
        for (Player carrier : Bukkit.getOnlinePlayers()) {
            if (!carrier.isOnline()) continue;
            sendCore(carrier, "MANHUNT_STATUS", Integer.toString(queuedPlayers), Integer.toString(capacity));
            return;
        }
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
