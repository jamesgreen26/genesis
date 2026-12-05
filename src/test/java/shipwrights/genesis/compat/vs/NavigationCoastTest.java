package shipwrights.genesis.compat.vs;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.serialization.Lifecycle;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.MappedRegistry;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.MinecraftBootstrap;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.orbit.*;

class NavigationCoastTest {
    @Test
    void readOnlyFleetSampleUsesAnalyticTranslationAndRotatingMemberOffset() {
        MinecraftBootstrap.bootstrap();
        var model = CelestialOrbitalSnapshot.build(
                new MappedRegistry<>(Celestial.REGISTRY_KEY, Lifecycle.stable()), Set.of(), true, 100);
        var start = Epoch.ofTicks(100);
        var state = new StateVector(new Vector3d(50, 0, 0), new Vector3d(10, 0, 0));
        var member = new CoastLedger.Member(
                41, new Vector3d(2, 0, 0), new Quaterniond(), new Vector3d(0, Math.PI, 0), new Vector3d(0, 0, 1));
        var group = new CoastLedger.Group(2, "space", "", new CoastArc(start, Optional.empty(), state, null), state,
                100, 100, false, 0, List.of(member), 3, null);
        var vessel = new NavigationSurvey.Vessel(41, null, group, member, 110);
        var seed = new NavigationSeed(7, 10, 1, start, false, Optional.empty(), state);
        var at = vessel.at(seed, model, () -> false);
        assertNotNull(at);
        assertEquals(0, new Vector3d(55, 0, -2).distance(at.position()), 1e-10);
        assertEquals(0, new Vector3d(11, 0, 0).distance(at.velocity()), 1e-10);
        assertEquals(new Vector3d(50, 0, 0), group.global().position());
        assertEquals(new Vector3d(2, 0, 0), member.offset());
        assertNull(vessel.at(
                new NavigationSeed(7, 11, 1, start.plus(500), true, Optional.empty(), state), model, () -> false));
    }
}
