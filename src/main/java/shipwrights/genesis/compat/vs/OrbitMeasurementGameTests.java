package shipwrights.genesis.compat.vs;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.compat.Compat;

@GameTestHolder(GenesisMod.MOD_ID)
@PrefixGameTestTemplate(false)
public class OrbitMeasurementGameTests {
    private static final String TEMPLATE = "celestialtravelgametests.emptyplatform";

    @GameTest(template = TEMPLATE, batch = "free_flight", timeoutTicks = 30000)
    public static void orbitalFreeFlight(GameTestHelper helper) {
        if (Compat.isVsLoaded()) OrbitMeasurementTestCases.freeFlight(helper);
        else helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = "orbit_measurements", timeoutTicks = 30000)
    public static void orbitalSleepAndClock(GameTestHelper helper) {
        if (Compat.isVsLoaded()) OrbitMeasurementTestCases.sleep(helper);
        else helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = "orbit_measurements", timeoutTicks = 30000)
    public static void orbitalPointGravity(GameTestHelper helper) {
        if (Compat.isVsLoaded()) OrbitMeasurementTestCases.orbits(helper, false);
        else helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = "analytic_orbits", timeoutTicks = 30000)
    public static void orbitalVelocityChange(GameTestHelper helper) {
        if (Compat.isVsLoaded()) OrbitMeasurementTestCases.orbits(helper, true);
        else helper.succeed();
    }
}
