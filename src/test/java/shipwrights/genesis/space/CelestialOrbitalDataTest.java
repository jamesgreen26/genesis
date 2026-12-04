package shipwrights.genesis.space;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.MinecraftBootstrap;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.ValidationReport.Code;
import shipwrights.genesis.space.travel.CelestialTravel;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CelestialOrbitalDataTest {
    private static final ResourceLocation SUN = GenesisMod.id("sun");
    private static final ResourceLocation OVERWORLD = ResourceLocation.fromNamespaceAndPath("minecraft", "overworld");
    private static final ResourceLocation MOON = GenesisMod.id("moon");

    @BeforeAll
    static void setUp() {
        MinecraftBootstrap.bootstrap();
        Celestial.TransformProvider.REGISTRY.putIfAbsent(StaticTransformProvider.TYPE, StaticTransformProvider.CODEC);
        Celestial.TransformProvider.REGISTRY.putIfAbsent(OrbitingTransformProvider.TYPE, OrbitingTransformProvider.CODEC);
    }

    @Test
    void gravitationalParameterUsesSurfaceGravityAndRadius() throws IOException {
        Celestial sun = decode(json(SUN));
        assertEquals(115_200_000, sun.mu());
        assertEquals(0, new Celestial(false, false, 0, 0, 1, 2, sun.transformProvider()).mu());
        assertEquals(0, new Celestial(false, false, 768, 0, sun.transformProvider()).mu());
    }

    @Test
    void sphereOfInfluenceIsStrictlyOptionalAndRoundTrips() throws IOException {
        JsonObject json = json(MOON);
        Celestial moon = decode(json);
        assertEquals(Optional.empty(), moon.sphereOfInfluence());
        assertFalse(encode(moon).has("sphereOfInfluence"));
        assertEquals(moon, decode(encode(moon)));

        json.addProperty("sphereOfInfluence", 1550.25);
        moon = decode(json);
        assertEquals(Optional.of(1550.25), moon.sphereOfInfluence());
        assertEquals(1550.25, encode(moon).get("sphereOfInfluence").getAsDouble());
        assertEquals(moon, decode(encode(moon)));
        json.addProperty("sphereOfInfluence", "bad");
        assertTrue(Celestial.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
    }

    @Test
    void shippedSystemContainsMoonAndUsesConservativeEncounterRadii() throws IOException {
        Registry<Celestial> registry = registry(Map.of(SUN, decode(json(SUN)), OVERWORLD, decode(json(OVERWORLD)), MOON, decode(json(MOON))));
        Set<ResourceLocation> dimensions = Set.of(OVERWORLD, MOON);
        var snapshot = CelestialOrbitalSnapshot.build(registry, dimensions, true, 1000);
        var system = snapshot.system();
        assertTrue(system.validationReport().warnings().isEmpty(), system.validationReport()::toString);
        var overworld = system.body(OVERWORLD.toString());
        var moon = system.body(MOON.toString());
        assertEquals(Optional.of(SUN.toString()), overworld.parent());
        assertEquals(Optional.of(OVERWORLD.toString()), moon.parent());
        assertEquals(120000 * Math.pow(overworld.mu() / system.body(SUN.toString()).mu(), 0.4), overworld.soi(), 1e-9);
        assertTrue(overworld.soi() > 6000 + moon.soi());
        for (var id : registry.keySet()) {
            var body = system.body(id.toString());
            double halfDiagonal = registry.get(id).size() * Math.sqrt(3) / 2;
            assertEquals(halfDiagonal + 1, body.minimumRadius(), 1e-12);
            assertEquals(dimensions.contains(id), body.arrivalRadius().isPresent());
            body.arrivalRadius().ifPresent(radius -> assertEquals(halfDiagonal + CelestialTravel.ARRIVAL_DISTANCE, radius, 1e-12));
        }
        double speed = snapshot.velocity(OVERWORLD.toString(), Epoch.ofTicks(0)).length();
        assertEquals(31, speed, 0.1);
        assertEquals(487000, 2 * Math.PI * 120000 * 20 / speed, 500);
    }

    @Test
    void inconsistentDataReportsMissingParentsAndTooSmallSpheresWithoutEditingAuthoredData() throws IOException {
        JsonObject sun = json(SUN);
        sun.addProperty("sphereOfInfluence", 5);
        Registry<Celestial> registry = registry(Map.of(SUN, decode(sun), MOON, decode(json(MOON))));
        var system = CelestialOrbitalSnapshot.build(registry, Set.of(), true, 1000).system();
        var warnings = system.validationReport().warnings();
        assertTrue(warnings.stream().anyMatch(w -> w.code() == Code.MISSING_PARENT && w.bodyId().equals(MOON.toString())));
        assertTrue(warnings.stream().anyMatch(w -> w.code() == Code.SOI_BELOW_MINIMUM_RADIUS && w.bodyId().equals(SUN.toString())));
        assertEquals(Optional.of(5.0), registry.get(SUN).sphereOfInfluence());
        assertNull(system.body(MOON.toString()));
        assertEquals(Optional.of(OVERWORLD), registry.get(MOON).transformProvider().parent());
    }

    private static Registry<Celestial> registry(Map<ResourceLocation, Celestial> entries) {
        var registry = new MappedRegistry<>(Celestial.REGISTRY_KEY, Lifecycle.stable());
        entries.forEach((id, body) -> registry.register(ResourceKey.create(Celestial.REGISTRY_KEY, id), body, Lifecycle.stable()));
        return registry.freeze();
    }

    private static JsonObject json(ResourceLocation id) throws IOException {
        String path = "/data/" + id.getNamespace() + "/genesis/celestial/" + id.getPath() + ".json";
        try (var reader = new InputStreamReader(Objects.requireNonNull(CelestialOrbitalDataTest.class.getResourceAsStream(path), path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static Celestial decode(JsonObject json) {
        return Celestial.CODEC.parse(JsonOps.INSTANCE, json).result().orElseThrow();
    }

    private static JsonObject encode(Celestial body) {
        return Celestial.CODEC.encodeStart(JsonOps.INSTANCE, body).result().orElseThrow().getAsJsonObject();
    }
}
