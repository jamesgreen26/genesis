package shipwrights.genesis.compat.vs;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import shipwrights.genesis.compat.Compat;

@GameTestHolder("genesis_orbit_test")
@PrefixGameTestTemplate(false)
public class OrbitProductionGameTests {
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "movingPlanet", timeoutTicks = 30000)
    public static void movingPlanet(GameTestHelper helper) {
        OrbitMeasurementTestCases.dynamics(helper, "movingPlanet", 18);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "planetExit", timeoutTicks = 30000)
    public static void planetExit(GameTestHelper helper) {
        OrbitMeasurementTestCases.dynamics(helper, "planetExit", 0.6);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "planetEntry", timeoutTicks = 30000)
    public static void planetEntry(GameTestHelper helper) {
        OrbitMeasurementTestCases.dynamics(helper, "planetEntry", 0.6);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "daylightFrozen", timeoutTicks = 30000)
    public static void daylightFrozen(GameTestHelper helper) {
        OrbitMeasurementTestCases.dynamics(helper, "daylightFrozen", 8);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "obstructed_jump", timeoutTicks = 30000)
    public static void occupiedLanding(GameTestHelper helper) {
        OrbitMeasurementTestCases.dynamics(helper, "blockedJump", 2);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "timeJumps", timeoutTicks = 30000)
    public static void timeJumps(GameTestHelper helper) {
        OrbitMeasurementTestCases.dynamics(helper, "timeJumps", 5);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", timeoutTicks = 30000)
    public static void stationaryShipGravity(GameTestHelper helper) {
        helper.assertTrue(Compat.isVsLoaded(), "VS is required for this fixture");
        OrbitMeasurementTestCases.live(helper);
    }
}
