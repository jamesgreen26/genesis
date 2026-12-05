package shipwrights.genesis.content.navigation;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import shipwrights.genesis.content.GenesisBlocks;
import shipwrights.genesis.space.OrbitalMode;

@GameTestHolder("genesis_orbit_navigation")
@PrefixGameTestTemplate(false)
public class NavigationGameTests {
    @GameTest(template = "celestialtravelgametests.emptyplatform")
    public static void placementAndRemoval(GameTestHelper h) {
        boolean enabled = "on".equals(System.getProperty("genesis.navigationStage"));
        h.assertTrue(enabled == OrbitalMode.snapshot().isPresent(), "Unexpected orbital fixture mode");
        var pos = new BlockPos(1, 2, 1);
        h.setBlock(pos, GenesisBlocks.NAV_PROJECTOR.get());
        var block = (NavigationProjector) h.getLevel().getBlockEntity(h.absolutePos(pos));
        h.assertTrue(block != null, "Missing projector block entity");
        var state = block.getBlockState();
        h.assertTrue(
                state.getTicker(h.getLevel(), NavigationProjector.TYPE.get()) == null, "Unexpected projector ticker");
        h.setBlock(pos, Blocks.AIR);
        h.assertTrue(block.isRemoved(), "Projector survived removal");
        h.succeed();
    }
}
