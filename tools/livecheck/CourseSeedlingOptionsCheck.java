package com.lcodexs.coursealarm;

import java.util.Map;

/** Exercises the production adapter against the public options shape in all three host APKs. */
public final class CourseSeedlingOptionsCheck {
    public static final class Options {
        // The Calendar helper requests a panel even for UPDATE; capsule=false also sets milestone.
        Boolean panel = true;
        boolean milestone = true, hide;
        Map<?, ?> hosts;
        public Map<?, ?> getShowHostMap() { return hosts; }
        public void setShowHostMap(Map<?, ?> value) { hosts = value; }
        public void setRequestShowPanel(Boolean value) { panel = value; }
        public void setRequestHideStatusBar(boolean value) { hide = value; }
        public void setMilestone(boolean value) { milestone = value; }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        var route = new CourseSeedlingOptions(Options.class, "status", "notification", "aod");
        Options start = new Options();
        route.apply(start, true, false, false, false);
        check(Boolean.TRUE.equals(start.panel) && start.milestone && start.hosts == null,
                "initial native reminder must keep Calendar's presentation");

        for (int minute = 0; minute < 4; minute++) {
            Options tick = new Options();
            route.apply(tick, false, false, false, false);
            check(tick.panel == null && !tick.milestone && !tick.hide && tick.hosts == null,
                    "countdown tick " + minute + " must not open, close, or hide the native card");
        }

        Options aod = new Options();
        aod.hosts = Map.of("other", false);
        route.apply(aod, false, false, false, true);
        check(aod.panel == null && !aod.milestone && aod.hosts.equals(Map.of("aod", true, "other", false)),
                "AOD-only updates must also be silent and preserve other hosts");

        for (boolean first : new boolean[]{true, false}) {
            Options astra = new Options();
            route.apply(astra, first, true, true, true);
            check(Boolean.FALSE.equals(astra.panel) && astra.hide && astra.milestone == first
                    && astra.hosts.equals(Map.of("status", false, "notification", true, "aod", true)),
                    "Astra must retain the notification without creating a second capsule");
        }

        Options handoff = new Options();
        handoff.hide = true;
        route.apply(handoff, false, false, true, false);
        check(handoff.panel == null && !handoff.milestone && !handoff.hide
                && handoff.hosts.equals(Map.of("status", true, "notification", true)),
                "keep-visible and return from Astra must restore native routing without popping the panel");
        System.out.println("Native Seedling START, minute UPDATE, AOD and Astra routing checks passed");
    }
}
