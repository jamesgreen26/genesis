package shipwrights.genesis.content.navigation;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.server.level.ServerLevel;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.compat.Compat;
import shipwrights.genesis.compat.vs.VsCompat;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.Celestial;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

public final class NavigationProjectorBlock extends BaseEntityBlock {
    public NavigationProjectorBlock(Properties properties) {
        super(properties);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new NavigationProjector(pos, state);
    }

    @Override
    public InteractionResult use(
            BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        if (hand != InteractionHand.MAIN_HAND || !player.getItemInHand(hand).isEmpty()
                || !GenesisMod.isSpaceDimension(level)
                || !OrbitalMode.enabled(level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY))
                || !Compat.isVsLoaded())
            return InteractionResult.PASS;
        if (level instanceof ServerLevel server && level.getBlockEntity(pos) instanceof NavigationProjector projector) {
            int control = hit.getDirection() == Direction.UP ? 0
                    : hit.getDirection() == Direction.EAST   ? 1
                    : hit.getDirection() == Direction.NORTH  ? 3
                                                             : 2;
            VsCompat.projectorControl(server, projector, player, control, player.isShiftKeyDown() ? -1 : 1);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
