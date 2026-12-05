package shipwrights.genesis.compat.vs;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("genesis_orbit_lifecycle")
@PrefixGameTestTemplate(false)
public class OrbitalLifecycleGameTests {
    @GameTest(template = "celestialtravelgametests.emptyplatform", timeoutTicks = 1600)
    public static void lifecycle(GameTestHelper helper) throws Exception {
        OrbitalLifecycleTestCases.lifecycle(helper);
    }
}
