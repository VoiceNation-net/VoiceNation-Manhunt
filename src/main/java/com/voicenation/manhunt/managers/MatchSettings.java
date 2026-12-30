package com.voicenation.manhunt.managers;

public final class MatchSettings {
    public enum RatioOption {
        ONE_V_X("1vX", 1, 0),
        TEN_NINETY("10:90", 0, 10),
        TWENTY_EIGHTY("20:80", 0, 20),
        THIRTY_SEVENTY("30:70", 0, 30),
        FORTY_SIXTY("40:60", 0, 40),
        FIFTY_FIFTY("50:50", 0, 50),
        TWO_V_X("2vX", 2, 0);

        private final String label;
        private final int fixedSpeedrunnerCount;
        private final int speedrunnerPercent;

        RatioOption(String label, int fixedSpeedrunnerCount, int speedrunnerPercent) {
            this.label = label;
            this.fixedSpeedrunnerCount = fixedSpeedrunnerCount;
            this.speedrunnerPercent = speedrunnerPercent;
        }

        public String label() {
            return label;
        }

        int speedrunnerCount(int playerCount) {
            if (playerCount <= 1) return playerCount;
            int count = fixedSpeedrunnerCount > 0
                    ? fixedSpeedrunnerCount
                    : (int) Math.round(playerCount * (speedrunnerPercent / 100.0));
            return Math.max(1, Math.min(playerCount - 1, count));
        }
    }

    public enum HeadstartOption {
        ZERO_SECONDS(0),
        FIFTEEN_SECONDS(15),
        THIRTY_SECONDS(30),
        FORTY_FIVE_SECONDS(45),
        SIXTY_SECONDS(60);

        private final int seconds;

        HeadstartOption(int seconds) {
            this.seconds = seconds;
        }

        public int seconds() {
            return seconds;
        }

        public String label() {
            return seconds + "s";
        }

        public static HeadstartOption fromSeconds(int seconds) {
            for (HeadstartOption option : values()) {
                if (option.seconds == seconds) return option;
            }
            return null;
        }
    }

    public enum RunnerDeathMode {
        SPECTATOR("Spectator"),
        BECOME_HUNTER("Become Hunter");

        private final String label;

        RunnerDeathMode(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum PortalTrackingMode {
        DISABLED("Disabled"),
        ENABLED("Enabled");

        private final String label;

        PortalTrackingMode(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public static final RatioOption DEFAULT_RATIO = RatioOption.THIRTY_SEVENTY;
    public static final HeadstartOption DEFAULT_HEADSTART = HeadstartOption.THIRTY_SECONDS;
    public static final RunnerDeathMode DEFAULT_RUNNER_DEATH_MODE = RunnerDeathMode.SPECTATOR;
    public static final PortalTrackingMode DEFAULT_PORTAL_TRACKING_MODE = PortalTrackingMode.DISABLED;

    private RatioOption ratio = DEFAULT_RATIO;
    private HeadstartOption headstart = DEFAULT_HEADSTART;
    private RunnerDeathMode runnerDeathMode = DEFAULT_RUNNER_DEATH_MODE;
    private PortalTrackingMode portalTrackingMode = DEFAULT_PORTAL_TRACKING_MODE;

    public RatioOption ratio() {
        return ratio;
    }

    public HeadstartOption headstart() {
        return headstart;
    }

    public RunnerDeathMode runnerDeathMode() {
        return runnerDeathMode;
    }

    public PortalTrackingMode portalTrackingMode() {
        return portalTrackingMode;
    }

    public void setRatio(RatioOption ratio) {
        this.ratio = java.util.Objects.requireNonNull(ratio, "ratio");
    }

    public void setHeadstart(HeadstartOption headstart) {
        this.headstart = java.util.Objects.requireNonNull(headstart, "headstart");
    }

    public void setRunnerDeathMode(RunnerDeathMode runnerDeathMode) {
        this.runnerDeathMode = java.util.Objects.requireNonNull(runnerDeathMode, "runnerDeathMode");
    }

    public void setPortalTrackingMode(PortalTrackingMode portalTrackingMode) {
        this.portalTrackingMode = java.util.Objects.requireNonNull(portalTrackingMode, "portalTrackingMode");
    }
}
