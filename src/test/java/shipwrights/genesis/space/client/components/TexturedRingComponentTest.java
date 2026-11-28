package shipwrights.genesis.space.client.components;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.Time;
import shipwrights.genesis.space.client.components.TexturedRingComponent.Axis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TexturedRingComponentTest {

    private static TexturedRingComponent parse(String json) {
        return TexturedRingComponent.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).result().orElseThrow();
    }

    @Test
    void codec_ringIsAroundTheYAxisUnlessToldOtherwise() {
        assertEquals(new TexturedRingComponent(1.5, 2.5, Axis.Y, 0), parse("{\"innerSize\": 1.5, \"outerSize\": 2.5}"));
    }

    @Test
    void codec_readsTheAxis() {
        assertEquals(Axis.X, parse("{\"innerSize\": 1.5, \"outerSize\": 2.5, \"axis\": \"x\"}").axis());
        assertEquals(Axis.Z, parse("{\"innerSize\": 1.5, \"outerSize\": 2.5, \"axis\": \"z\"}").axis());
    }

    @Test
    void codec_rejectsWhatIsNotAnAxis() {
        var result = TexturedRingComponent.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"innerSize\": 1.5, \"outerSize\": 2.5, \"axis\": \"w\"}"));
        assertTrue(result.error().isPresent());
    }

    @Test
    void codec_leavesOutTheAxisWhenItIsY() {
        JsonElement aroundY = TexturedRingComponent.CODEC
                .encodeStart(JsonOps.INSTANCE, new TexturedRingComponent(1.5, 2.5, Axis.Y, 0)).result().orElseThrow();
        JsonElement aroundX = TexturedRingComponent.CODEC
                .encodeStart(JsonOps.INSTANCE, new TexturedRingComponent(1.5, 2.5, Axis.X, 0)).result().orElseThrow();

        assertFalse(aroundY.getAsJsonObject().has("axis"));
        assertEquals("x", aroundX.getAsJsonObject().get("axis").getAsString());
    }

    @Test
    void codec_readsTheRotationSpeed() {
        assertEquals(-0.5, parse("{\"innerSize\": 1.5, \"outerSize\": 2.5, \"rotationSpeed\": -0.5}").rotationSpeed());
    }

    @Test
    void codec_leavesOutTheRotationSpeedWhenItIsZero() {
        JsonElement still = TexturedRingComponent.CODEC
                .encodeStart(JsonOps.INSTANCE, new TexturedRingComponent(1.5, 2.5, Axis.Y, 0)).result().orElseThrow();
        JsonElement turning = TexturedRingComponent.CODEC
                .encodeStart(JsonOps.INSTANCE, new TexturedRingComponent(1.5, 2.5, Axis.Y, 2)).result().orElseThrow();

        assertFalse(still.getAsJsonObject().has("rotationSpeed"));
        assertEquals(2, turning.getAsJsonObject().get("rotationSpeed").getAsDouble());
    }

    /// At one lap a day, the texture slides once around the middle of the ring a day: each side's as long there as
    /// twice the distance out to it, so 8 times that around, here 16 of the ring's widths
    @Test
    void slide_goesOnceAroundTheMiddleOfTheRingPerLap() {
        TexturedRingComponent ring = new TexturedRingComponent(1.5, 2.5, Axis.Y, 1);
        double repeat = 100;
        assertEquals(0, ring.slide(new Time(0, 0), repeat), 1e-6);
        assertEquals(4, ring.slide(new Time(6000, 0), repeat), 1e-4);
        assertEquals(16, ring.slide(new Time(24000, 0), repeat), 1e-4);
        assertEquals(-4, new TexturedRingComponent(1.5, 2.5, Axis.Y, -1).slide(new Time(6000, 0), repeat), 1e-4);
        assertEquals(0, new TexturedRingComponent(1.5, 2.5, Axis.Y, 0).slide(new Time(6000, 0), repeat));
    }

    /// Only as far as within a repeat of the texture, however long it's been, so it's as precise as ever
    @Test
    void slide_staysWithinARepeatOfTheTexture() {
        TexturedRingComponent ring = new TexturedRingComponent(1.5, 2.5, Axis.Y, 3);
        // A thousand years of days on, and a quarter of a day
        long days = 365_000L * 24000;
        float slide = ring.slide(new Time(days + 6000, 0), 1);
        assertTrue(Math.abs(slide) < 1);
        // A quarter of a day's three laps of 16 widths is 12, a whole number of repeats
        assertEquals(0, slide, 1e-3);
        assertEquals(0.5, ring.slide(new Time(days + 6000 + 250, 0), 1), 1e-3);
    }

    @Test
    void axis_ringIsFlatAlongTheAxisItIsAround() {
        for (Axis axis : Axis.values()) {
            Vector3f point = axis.place(3, 5);
            assertEquals(0, point.get(axis.ordinal()), axis + " should be left at zero");
            assertEquals(34, point.lengthSquared(), 1e-6, "Both of the plane's directions should be kept");
        }
    }

    @Test
    void axis_planeTurnsTheSameWayAroundEachAxis() {
        // The plane's first direction crossed with its second points the same way along each axis
        for (Axis axis : Axis.values()) {
            Vector3f normal = axis.place(1, 0).cross(axis.place(0, 1));
            assertEquals(-1, normal.get(axis.ordinal()), 1e-6, axis.toString());
        }
    }
}
