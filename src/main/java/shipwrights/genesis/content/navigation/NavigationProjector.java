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
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import shipwrights.genesis.space.orbit.NavigationView.Zoom;
import shipwrights.genesis.config.GenesisServerConfig;

public final class NavigationProjector extends BlockEntity {
    public static final DeferredRegister<BlockEntityType<?>> TYPES =
            DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, GenesisMod.MOD_ID);
    public static final RegistryObject<BlockEntityType<NavigationProjector>> TYPE = TYPES.register("nav_projector",
            () -> BlockEntityType.Builder.of(NavigationProjector::new, GenesisBlocks.NAV_PROJECTOR.get()).build(null));
    public NavigationPacket frame;
    public NavigationPacket previous;
    public long received, observedTick;
    public Epoch observedSky;
    public Future<NavigationPacket> job;
    public long ship, requestedAt, seedRevision;
    public boolean cycling;
    public String owner;
    public long revision;

    public NavigationProjector(BlockPos pos, BlockState state) {
        super(TYPE.get(), pos, state);
    }

    public Zoom zoom = Zoom.PRIMARY;
    private static final double[] MAGNIFICATION = {1, 1.5, 2, 3, .5, .75};
    public int diameter = 3, zoomStep;
    public boolean visibilitySize;
    public double magnification() {
        return MAGNIFICATION[zoomStep];
    }
    public String target = "";
    public long fleetCursor = Long.MIN_VALUE;
    public double lastRange;
    public long settings, scheduledSettings;

    public void change(int control, int direction, String selected) {
        if (control == 0) zoom = Zoom.values()[Math.floorMod(zoom.ordinal() + direction, Zoom.values().length)];
        if (control == 1) {
            int max = GenesisServerConfig.projectorDiameter();
            diameter = 2 + Math.floorMod(Math.min(max, diameter) - 2 + direction, max - 1);
        }
        if (control == 2) target = selected;
        if (control == 3) zoomStep = Math.floorMod(zoomStep + direction, MAGNIFICATION.length);
        if (control == 4) visibilitySize = !visibilitySize;
        if (control == 0) lastRange = 0;
        if (control != 4) settings++;
        setChanged();
        if (level != null) level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 2);
    }
    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        tag.putInt("Zoom", zoom.ordinal());
        tag.putInt("Size", diameter);
        tag.putInt("ZoomStep", zoomStep);
        tag.putBoolean("VisibilitySize", visibilitySize);
        tag.putString("Target", target);
    }
    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        zoom = Zoom.values()[Math.floorMod(tag.getInt("Zoom"), Zoom.values().length)];
        diameter = tag.contains("Size") ? Math.max(2, Math.min(6, tag.getInt("Size"))) : 3;
        zoomStep = Math.floorMod(tag.getInt("ZoomStep"), MAGNIFICATION.length);
        visibilitySize = tag.getBoolean("VisibilitySize");
        String id = tag.getString("Target");
        target = id.length() <= 128 ? id : "";
    }
    @Override
    public CompoundTag getUpdateTag() {
        return saveWithoutMetadata();
    }
    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel server && GenesisMod.isSpaceDimension(level)
                && OrbitalMode.snapshot().isPresent() && Compat.isVsLoaded())
            VsCompat.registerProjector(server, this);
    }

    @Override
    public void onChunkUnloaded() {
        detach();
        super.onChunkUnloaded();
    }

    private void detach() {
        if (level instanceof ServerLevel && GenesisMod.isSpaceDimension(level) && OrbitalMode.snapshot().isPresent()
                && Compat.isVsLoaded())
            VsCompat.unregisterProjector(this);
        if (job != null) job.cancel(true);
        job = null;
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        revision++;
        detach();
    }

    @Override
    public AABB getRenderBoundingBox() {
        return new AABB(worldPosition).inflate(4, 8, 4);
    }
}
