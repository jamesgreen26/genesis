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
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "cancelGroup")
    public static void cancelGroup(GameTestHelper helper) {
        ShipTravelTestCases.veto(helper, true);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "rollbackRider")
    public static void rollbackRider(GameTestHelper helper) {
        ShipTravelTestCases.veto(helper, false);
    }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "standingDrag")
    public static void standingDrag(GameTestHelper helper) {
        ShipTravelTestCases.standingDrag(helper);
    }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "cornerSweep")
    public static void cornerSweep(GameTestHelper helper) {
        ShipTravelTestCases.cornerSweep(helper);
    }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "jointedTransfer", timeoutTicks = 200)
    public static void jointedTransfer(GameTestHelper helper) {
        ShipTravelTestCases.joinedShipsTravelTogether(helper);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "transferCargo", timeoutTicks = 200)
    public static void transferCargo(GameTestHelper helper) {
        ShipTravelTestCases.roomTravelsWithShip(helper);
    }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "ineligibleStack")
    public static void ineligibleStack(GameTestHelper helper) {
        ShipTravelTestCases.veto(helper, false, true);
    }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "standingPlayer")
    public static void standingPlayer(GameTestHelper helper) {
        ShipTravelTestCases.standingPlayer(helper);
    }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "cargoRollback")
    public static void cargoRollback(GameTestHelper helper) {
        ShipTravelTestCases.cargoRollback(helper);
    }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "beforeTerrain")
    public static void beforeTerrain(GameTestHelper helper) { ShipTravelTestCases.cargoRollback(helper,true); }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "returnVeto")
    public static void returnVeto(GameTestHelper helper) { ShipTravelTestCases.veto(helper,false,false,true); }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "liveCorner", timeoutTicks = 200)
    public static void liveCorner(GameTestHelper helper) { ShipTravelTestCases.liveSweep(helper,false); }

    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "liveDeparture", timeoutTicks = 200)
    public static void liveDeparture(GameTestHelper helper) { ShipTravelTestCases.liveSweep(helper,true); }
    @GameTest(template = "celestialtravelgametests.emptyplatform", batch = "vetoRecovery", timeoutTicks = 200)
    public static void vetoRecovery(GameTestHelper helper) { ShipTravelTestCases.vetoRecovery(helper); }
}
