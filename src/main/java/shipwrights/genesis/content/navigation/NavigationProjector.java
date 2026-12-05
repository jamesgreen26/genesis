package shipwrights.genesis.content.navigation;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.compat.Compat;
import shipwrights.genesis.compat.vs.VsCompat;
import shipwrights.genesis.content.GenesisBlocks;
import shipwrights.genesis.network.NavigationPacket;

import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.OrbitalMode;

import java.util.concurrent.Future;

public final class NavigationProjector extends BlockEntity {
    public static final DeferredRegister<BlockEntityType<?>> TYPES = DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, GenesisMod.MOD_ID);
    public static final RegistryObject<BlockEntityType<NavigationProjector>> TYPE = TYPES.register("nav_projector", () -> BlockEntityType.Builder.of(NavigationProjector::new, GenesisBlocks.NAV_PROJECTOR.get()).build(null));
    public NavigationPacket frame;
    public NavigationPacket previous;
    public long received, observedTick;
    public Epoch observedSky;
    public Future<NavigationPacket> job;
    public long ship, requestedAt, seedRevision;
    public boolean cycling;
    public String owner;
    public long revision;

    public NavigationProjector(BlockPos pos, BlockState state) { super(TYPE.get(), pos, state); }

    @Override public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel server && GenesisMod.isSpaceDimension(level) && OrbitalMode.snapshot().isPresent() && Compat.isVsLoaded())
            VsCompat.registerProjector(server, this);
    }

    @Override public void onChunkUnloaded() {
        detach();
        super.onChunkUnloaded();
    }

    private void detach() {
        if (level instanceof ServerLevel && GenesisMod.isSpaceDimension(level) && OrbitalMode.snapshot().isPresent() && Compat.isVsLoaded())
            VsCompat.unregisterProjector(this);
        if (job != null) job.cancel(true);
        job = null;
    }

    @Override public void setRemoved() {
        super.setRemoved();
        revision++;
        detach();
    }

    @Override public AABB getRenderBoundingBox() { return new AABB(worldPosition).inflate(2, 3, 2); }
}
