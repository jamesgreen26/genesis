package shipwrights.genesis.compat.vs;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("genesis_orbit_travel")
@PrefixGameTestTemplate(false)
public class OrbitalTravelGameTests {
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "planetLaunchRest")
    public static void planetLaunchRest(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, false, true, false);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "planetLaunchMoving")
    public static void planetLaunchMoving(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, false, true, true);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "planetLandingRest")
    public static void planetLandingRest(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, false, false, false);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "planetLandingMoving")
    public static void planetLandingMoving(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, false, false, true);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "moonLaunchRest")
    public static void moonLaunchRest(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, true, true, false);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "moonLaunchMoving")
    public static void moonLaunchMoving(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, true, true, true);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "moonLandingRest")
    public static void moonLandingRest(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, true, false, false);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "moonLandingMoving")
    public static void moonLandingMoving(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, true, false, true);
    }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "partialFrame")
    public static void partialFrame(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, false, true, true, 2);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "stalledFrame")
    public static void stalledFrame(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, true, false, true, 3);
    }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "generationFallback")
    public static void generationFallback(GameTestHelper helper) {
        ShipTravelTestCases.crossing(helper, false, true, true, -1);
    }
}
