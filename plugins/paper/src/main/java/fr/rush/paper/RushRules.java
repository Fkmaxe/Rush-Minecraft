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

    /** Training: one TNT jump, from take-off to landing, for the chat (French decimals). */
    static String jumpReport(double distance, double height, int ticks, int boosts, boolean record) {
        return String.format(Locale.FRANCE, "<gray>Saut :</gray> <yellow><bold>%.1f blocs</bold></yellow> <dark_gray>•</dark_gray> <gray>hauteur</gray> <white>+%.1f</white>"
                + " <dark_gray>•</dark_gray> <white>%.2f s</white>%s%s", distance, Math.max(0, height), ticks / 20.0,
            boosts > 1 ? " <dark_gray>•</dark_gray> <red>" + boosts + " TNT</red>" : "", record ? " <gold><bold>Record !</bold></gold>" : "");
    }

    /**
     * No-build wall between two neighbouring spawn beds a and b: the band of the given half-width around the ray going
     * from the map centre c through the middle of the two beds, from {@code start} blocks of the centre (the mid stays
     * free) out to the border. Any bridge from one spawn to the other that avoids the mid has to cross it. Spawns facing
     * each other across the mid (middle of the beds within {@code start} of the centre) have no wall.
     */
    static boolean betweenSpawns(double x, double z, double cx, double cz,
                                 double ax, double az, double bx, double bz, double start, double halfWidth) {
        double dx = (ax + bx) / 2 - cx, dz = (az + bz) / 2 - cz, length = Math.hypot(dx, dz);
        if (length < start) return false;
        double vx = x - cx, vz = z - cz;
        double along = (vx * dx + vz * dz) / length, across = Math.abs(vx * dz - vz * dx) / length;
        return along >= start && across <= halfWidth;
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
