package shipwrights.genesis.compat.vs;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import shipwrights.genesis.compat.Compat;

@GameTestHolder("genesis_orbit_measurements")
@PrefixGameTestTemplate(false)
public class OrbitMeasurementGameTests {
    private static final String TEMPLATE = "celestialtravelgametests.emptyplatform";

    @GameTest(templateNamespace = "genesis_orbit_safety", template = TEMPLATE, batch = "surface_safety", timeoutTicks = 30000)
    public static void orbitalSurfaceSafety(GameTestHelper helper) {
        helper.assertTrue(Compat.isVsLoaded(), "VS is required for this fixture");
        OrbitMeasurementTestCases.safety(helper);
    }

    @GameTest(template = TEMPLATE, batch = "isolated_free", timeoutTicks = 200000)
    public static void isolatedFree(GameTestHelper helper) {
        if (Compat.isVsLoaded()) OrbitMeasurementTestCases.isolated(helper, "FREE");
        else helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = "isolated_point", timeoutTicks = 200000)
    public static void isolatedPoint(GameTestHelper helper) {
        if (Compat.isVsLoaded()) OrbitMeasurementTestCases.isolated(helper, "POINT");
        else helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = "isolated_reference", timeoutTicks = 200000)
    public static void isolatedReference(GameTestHelper helper) {
        if (Compat.isVsLoaded()) OrbitMeasurementTestCases.isolated(helper, "REFERENCE");
        else helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = "reference_orbits", timeoutTicks = 2000000)
    public static void orbitalReferenceGravity(GameTestHelper helper) {
        if (Compat.isVsLoaded()) OrbitMeasurementTestCases.references(helper);
        else helper.succeed();
    }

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
