package de.henner.lyricsinthesky.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GroundClearanceTest {
    /** Standing on flat land at y 64: the eyes are 1.62 above it. */
    private static final double EYES = 64 + 1.62;

    @Test
    void flatLandAndTheSeaLiftNothing() {
        assertEquals(0f, GroundClearance.groundDeg((x, z) -> 64, 0.5, EYES, 0.5, 0f, 20f));
        assertEquals(0f, GroundClearance.groundDeg((x, z) -> 63, 0.5, EYES, 0.5, 90f, 20f));
    }

    @Test
    void aHillInTheLinesDirectionIsMeasured() {
        // A hill 30 to 60 blocks to the south (yaw 0 looks south, +z), 40 blocks wide, its top at y 80.
        GroundClearance.Terrain hill = (x, z) -> x >= -20 && x <= 20 && z >= 30 && z <= 60 ? 80 : 64;
        float south = GroundClearance.groundDeg(hill, 0.5, EYES, 0.5, 0f, 20f);
        assertEquals(Math.toDegrees(Math.atan2(80 - EYES, 32)), south, 0.01, "seen highest from 32 blocks");
        // Behind the player or to the side, the hill does not count.
        assertEquals(0f, GroundClearance.groundDeg(hill, 0.5, EYES, 0.5, 180f, 20f));
        assertEquals(0f, GroundClearance.groundDeg(hill, 0.5, EYES, 0.5, 90f, 20f));
    }

    @Test
    void aHillBesideTheMiddleCountsWhereTheLineReaches() {
        // A hill to the south-west: the line looks south, 30° wide on either side reaches it.
        GroundClearance.Terrain hill = (x, z) -> x >= 10 && x <= 40 && z >= 20 && z <= 50 ? 90 : 64;
        assertEquals(0f, GroundClearance.groundDeg(hill, 0.5, EYES, 0.5, 0f, 2f));
        assertTrue(GroundClearance.groundDeg(hill, 0.5, EYES, 0.5, 0f, 30f) > 15f);
    }

    @Test
    void underARoofOrATreeTheSkyIsNotSeenAndNothingIsLifted() {
        GroundClearance.Terrain roof = (x, z) -> x == 0 && z == 0 ? 70 : z > 5 ? 100 : 64;
        assertEquals(0f, GroundClearance.groundDeg(roof, 0.5, EYES, 0.5, 0f, 20f));
    }

    @Test
    void aCliffRightInFrontLiftsNoHigherThanTheLimit() {
        assertEquals(GroundClearance.MAX_GROUND_DEG,
                GroundClearance.groundDeg((x, z) -> z >= 5 ? 200 : 64, 0.5, EYES, 0.5, 0f, 10f));
    }

    @Test
    void aLineIsLiftedUntilItsLowestRowClearsTheGround() {
        // As found in the game: a line of three rows placed 12° up reached about 14° below its middle.
        float drop = (float) (48 * Math.tan(Math.toRadians(14)));
        assertEquals(14f + 2.5f, GroundClearance.clear(12f, 0f, drop, 48f, 2.5f), 0.01f);
        // Behind a hill reaching 10° it goes 10° higher still.
        assertEquals(24f + 2.5f, GroundClearance.clear(12f, 10f, drop, 48f, 2.5f), 0.01f);
        // A line high enough stays where it is.
        assertEquals(40f, GroundClearance.clear(40f, 10f, drop, 48f, 2.5f), 0.01f);
        // Never above the zenith limit, unless it was placed there.
        assertEquals(GroundClearance.MAX_ELEVATION_DEG, GroundClearance.clear(12f, 40f, drop * 4, 48f, 2.5f), 0.01f);
    }
}
