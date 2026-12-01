package de.henner.lyricsinthesky.render;

import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * How high the ground reaches as seen from the eyes. Lyrics in the sky stand behind everything, like the sun, so a
 * line whose lowest row dips below the horizon, or below a hill, a forest or a house in its direction, vanished behind
 * it – into the ground, as players saw it. Lines are lifted until their lowest row clears what stands there.
 */
final class GroundClearance {
    /** Distances in blocks at which the terrain is looked at; beyond the last, hills sit low on the horizon anyway. */
    static final int[] DISTANCES = {6, 10, 16, 24, 32, 48, 64, 96, 128, 176};
    /**
     * Never lift for more than this: behind a cliff or a wall right in front the lyrics went up to 50°, above the top of
     * the screen.
     */
    static final float MAX_GROUND_DEG = 30f;
    /** Ground this low needs no other place: the line clears it with a small lift. */
    static final float LOW_GROUND_DEG = 6f;
    /** Other places beside the view a new line tries when its own is blocked. */
    static final int OTHER_PLACES = 3;
    /** Lines are never placed higher than this, whatever the ground. */
    static final float MAX_ELEVATION_DEG = 74f;

    private GroundClearance() {}

    /** The top of the terrain at a column: the height of the first free block above it, as Minecraft's heightmaps. */
    interface Terrain {
        int topAt(int x, int z);
    }

    /** The terrain of a world, by its heightmap of everything that blocks movement (blocks, leaves, water). */
    static Terrain of(Level level) {
        return (x, z) -> level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
    }

    /**
     * Degrees above the horizon the terrain reaches, seen from the eyes at {@code x, y, z}, over the directions
     * {@code yawDeg} ± {@code halfWidthDeg} (Minecraft yaw: 0 south, 90 west). 0 over flat land or the sea, and 0
     * under a roof, a tree or in a cave, where the sky is not seen anyway.
     */
    static float groundDeg(Terrain terrain, double x, double y, double z, float yawDeg, float halfWidthDeg) {
        if (terrain.topAt(Mth.floor(x), Mth.floor(z)) > y) {
            return 0f;
        }
        float highest = 0f;
        for (int step = -2; step <= 2; step++) {
            double yaw = Math.toRadians(yawDeg + halfWidthDeg * step / 2f);
            double dx = -Math.sin(yaw);
            double dz = Math.cos(yaw);
            for (int distance : DISTANCES) {
                int top = terrain.topAt(Mth.floor(x + dx * distance), Mth.floor(z + dz * distance));
                highest = Math.max(highest, (float) Math.toDegrees(Math.atan2(top - y, distance)));
            }
        }
        return Math.min(highest, MAX_GROUND_DEG);
    }

    /**
     * The elevation a line placed at {@code elevationDeg} is drawn at: lifted so that its lowest point, {@code
     * dropBlocks} below its middle at {@code distance} blocks, keeps {@code marginDeg} above the ground.
     */
    static float clear(float elevationDeg, float groundDeg, float dropBlocks, float distance, float marginDeg) {
        float lowest = groundDeg + (float) Math.toDegrees(Math.atan2(dropBlocks, distance)) + marginDeg;
        return Math.min(Math.max(elevationDeg, lowest), Math.max(elevationDeg, MAX_ELEVATION_DEG));
    }
}
