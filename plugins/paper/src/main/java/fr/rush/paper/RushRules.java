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

    /** Quarter turns of a bed facing, in Minecraft yaw order: south 0, west 1, north 2, east 3. */
    static int turns(String facing) {
        switch (facing) {
            case "south": return 0;
            case "west": return 1;
            case "north": return 2;
            case "east": return 3;
            default: throw new IllegalArgumentException("Orientation inconnue : " + facing);
        }
    }

    /** Horizontal offset turned by quarter turns, in the same direction as a yaw increasing by 90°. */
    static double[] rotate(double dx, double dz, int quarterTurns) {
        switch (Math.floorMod(quarterTurns, 4)) {
            case 1: return new double[]{-dz, dx};
            case 2: return new double[]{-dx, -dz};
            case 3: return new double[]{dz, -dx};
            default: return new double[]{dx, dz};
        }
    }

    /** Yaw kept in [-180, 180) after adding quarter turns. */
    static double turnYaw(double yaw, int quarterTurns) {
        double turned = (yaw + 90.0 * quarterTurns) % 360;
        if (turned >= 180) turned -= 360;
        if (turned < -180) turned += 360;
        return turned;
    }
}
