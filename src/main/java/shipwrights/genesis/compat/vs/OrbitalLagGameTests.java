package shipwrights.genesis.compat.vs;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("genesis_orbit_lag")
@PrefixGameTestTemplate(false)
public class OrbitalLagGameTests {
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "laggedClock", timeoutTicks = 30000)
    public static void laggedClock(GameTestHelper helper) {
        OrbitMeasurementTestCases.dynamics(helper, "laggedClock", 3);
    }
}
