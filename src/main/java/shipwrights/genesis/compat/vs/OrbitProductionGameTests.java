package shipwrights.genesis.compat.vs;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import shipwrights.genesis.compat.Compat;

@GameTestHolder("genesis_orbit_test")
@PrefixGameTestTemplate(false)
public class OrbitProductionGameTests {
    @GameTest(template = "celestialtravelgametests.emptyplatform", timeoutTicks = 30000)
    public static void stationaryShipGravity(GameTestHelper helper) {
        helper.assertTrue(Compat.isVsLoaded(), "VS is required for this fixture");
        OrbitMeasurementTestCases.live(helper);
    }
}
