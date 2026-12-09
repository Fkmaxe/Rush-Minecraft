package fr.rush.paper;

import java.util.Locale;

/** Small deterministic rules shared by gameplay and boundary checks. */
final class RushRules {
    private RushRules() {}

    static double healthAfterBed(double health, int bonus, int cap) {
        return Math.min(20 + cap, health + bonus);
    }

    static boolean generatorDue(int ticks, int first, int period) {
        return ticks >= first && (ticks - first) % period < 5;
    }

    /** Distribute a team total without multiplying it by the number of generators. */
    static int rewardShare(int total, int destinations, int index) {
        return total / destinations + (index < total % destinations ? 1 : 0);
    }

    static String fuseLabel(int ticks) {
        return String.format(Locale.ROOT, "%.2fs", Math.max(0, ticks) / 20.0);
    }
}
