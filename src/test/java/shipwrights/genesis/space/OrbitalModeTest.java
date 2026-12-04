package shipwrights.genesis.space;

import com.mojang.serialization.Lifecycle;
import io.netty.buffer.Unpooled;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.MinecraftBootstrap;
import shipwrights.genesis.network.OrbitalModePacket;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrbitalModeTest {
    @BeforeAll
    static void bootstrap() {
        MinecraftBootstrap.bootstrap();
    }

    @AfterEach
    void stop() {
        OrbitalMode.clearServerMode();
        OrbitalMode.setClientMode(null, false);
    }

    @Test
    void onlyLiveRegistriesUseOrbitalMode() {
        var server = registry();
        var client = registry();
        var offline = registry();
        OrbitalMode.setServerMode(server, true);
        assertFalse(OrbitalMode.enabled(client));
        OrbitalMode.setClientMode(client, OrbitalMode.loginPacket().enabled());
        assertTrue(OrbitalMode.enabled(server));
        assertTrue(OrbitalMode.enabled(client));
        assertFalse(OrbitalMode.enabled(offline));

        OrbitalMode.setClientMode(null, false);
        assertFalse(OrbitalMode.enabled(client));
        assertTrue(OrbitalMode.enabled(server));
        OrbitalMode.clearServerMode();
        assertFalse(OrbitalMode.enabled(server));
    }

    @Test
    void loginsFollowTheRunningServerUntilRestart() {
        var server = registry();
        var client = registry();
        boolean requested = true;
        OrbitalMode.setServerMode(server, requested);
        requested = false;
        syncLogin(client);
        assertTrue(OrbitalMode.enabled(client));

        OrbitalMode.clearServerMode();
        OrbitalMode.setServerMode(registry(), requested);
        syncLogin(client);
        assertFalse(OrbitalMode.enabled(server));
        assertFalse(OrbitalMode.enabled(client));
    }

    @Test
    void disabledStartupAndReloadNeverSampleCustomProviders() {
        var bodies = new MappedRegistry<>(Celestial.REGISTRY_KEY, Lifecycle.stable());
        List<String> calls = new ArrayList<>();
        ResourceLocation id = GenesisMod.id("custom");
        var provider = new Celestial.TransformProvider() {
            public Optional<ResourceLocation> parent() { calls.add("parent"); return Optional.empty(); }
            public OptionalDouble speedBound(Registry<Celestial> registry) { calls.add("speed"); return OptionalDouble.empty(); }
            public OptionalDouble accelerationBound(Registry<Celestial> registry) { calls.add("acceleration"); return OptionalDouble.empty(); }
            public Vector3d getPosition(Registry<Celestial> registry, Time time) { calls.add("position"); return new Vector3d(); }
            public Quaterniond getRotation(Registry<Celestial> registry, Time time) { calls.add("rotation"); return new Quaterniond(); }
            public ResourceLocation getType() { calls.add("type"); return id; }
        };
        bodies.register(ResourceKey.create(Celestial.REGISTRY_KEY, id), new Celestial(false, false, 10, 0, provider), Lifecycle.stable());
        var registry = bodies.freeze();
        OrbitalMode.setServerMode(registry, false);
        OrbitalMode.rebuild(registry, Set.of(), 1000);
        OrbitalMode.rebuild(registry, Set.of(), 1000);
        OrbitalMode.startGravityIfEnabled(() -> calls.add("registered"));
        assertEquals(List.of(), calls);
        assertTrue(OrbitalMode.snapshot().isEmpty());
    }

    private static void syncLogin(Registry<Celestial> client) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            OrbitalMode.loginPacket().encode(buffer);
            OrbitalMode.setClientMode(client, OrbitalModePacket.decode(buffer).enabled());
        } finally {
            buffer.release();
        }
    }

    private static Registry<Celestial> registry() {
        return new MappedRegistry<>(Celestial.REGISTRY_KEY, Lifecycle.stable()).freeze();
    }
}
