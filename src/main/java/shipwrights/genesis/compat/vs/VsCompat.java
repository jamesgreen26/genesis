package shipwrights.genesis.compat.vs;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import org.joml.Vector3d;
import net.minecraft.server.level.ServerLevel;
import shipwrights.genesis.content.navigation.NavigationProjector;
import com.mojang.logging.LogUtils;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import org.valkyrienskies.mod.api.ValkyrienSkies;
import org.valkyrienskies.mod.common.VSGameUtilsKt;
import org.valkyrienskies.mod.common.util.EntityDraggingInformation;
import org.valkyrienskies.mod.common.util.IEntityDraggingInformationProvider;
import shipwrights.genesis.config.GenesisServerConfig;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import java.util.stream.Collectors;
import net.minecraft.resources.ResourceKey;
import shipwrights.genesis.space.travel.CelestialTravel;
import shipwrights.genesis.space.travel.CelestialTravelEvent;

/// Genesis with Valkyrien Skies: ships travel between space and celestials' dimensions too (see {@link ShipTravel}),
/// taking along the ships joined to them and the entities aboard. Only reached when Valkyrien Skies is loaded (see
/// {@link shipwrights.genesis.compat.Compat}), so this package alone may use its classes
public final class VsCompat {
    static volatile ShipOrbitGravity gravityService;

    public static void projectorControl(ServerLevel level,NavigationProjector p,Player player,int control,int direction) {
        var service=gravityService;
        if(service==null || !level.mayInteract(player,p.getBlockPos())) return;
        var pos=p.getBlockPos(); var ship=VSGameUtilsKt.getShipManagingPos(level,pos);
        var centre=new Vector3d(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5);
        if(ship!=null) ship.getShipToWorld().transformPosition(centre);
        if(player.getEyePosition().distanceToSqr(centre.x,centre.y,centre.z)>Math.pow(player.getBlockReach()+Math.sqrt(3)/2,2)) return;
        String target=control==2?service.navigation.nextTarget(p.target,direction,ship==null?Long.MIN_VALUE:ship.getId()):p.target;
        p.change(control,direction,target);
    }

    public static void registerProjector(ServerLevel level, NavigationProjector projector) {
        if (gravityService != null) gravityService.navigation.register(projector);
    }

    public static void unregisterProjector(NavigationProjector projector) {
        if (gravityService != null) gravityService.navigation.remove(projector);
    }

    private static Handback drainer;
    static CoastTracking tracking() {
        return drainer != null ? drainer.tracker : gravityService == null ? null : gravityService.coast;
    }
    static boolean releasing(long id) {
        return drainer != null && drainer.tracker.owns(id);
    }

    private record Handback(
            MinecraftServer server, CoastTracking tracker, CoastLedger ledger, CelestialOrbitalSnapshot snapshot) {
        @SubscribeEvent
        public void tick(TickEvent.ServerTickEvent event) {
            if (event.phase == TickEvent.Phase.START && event.getServer() == server) drain();
        }
        @SubscribeEvent
        public void stopped(ServerStoppedEvent event) {
            if (event.getServer() == server) close();
        }
        void drain() {
            tracker.update(snapshot, false, true, null);
            if (ledger.groups.isEmpty()) {
                LogUtils.getLogger().info("Orbital handback complete");
                ledger.removeAfterHandback(server);
                close();
            } else if (server.getTickCount() % 100 == 0)
                LogUtils.getLogger().info("Orbital handback pending: {}", tracker.status());
        }
        void close() {
            tracker.close();
            MinecraftForge.EVENT_BUS.unregister(this);
            if (drainer == this) drainer = null;
        }
    }

    private VsCompat() {}

    public static Iterable<? extends Entity> dragCandidates(Iterable<? extends Entity> entities) {
        var service = gravityService;
        return service == null ? entities : service.standing.candidates(entities);
    }

    public static void init(IEventBus forgeBus) {
        if (!ShipTeleport.isAvailable()) return;
        forgeBus.addListener(ShipTravel::onLevelTick);
        forgeBus.addListener(VsCompat::onCelestialTravel);
        ValkyrienSkies.api().getPhysTickEvent().on(ShipConnections::onPhysTick);
    }

    public static void flushCoasts() {
        var gravity = gravityService;
        if (gravity != null) gravity.flushCoasts();
    }

    public static void handBack(MinecraftServer server) {
        var ledger = CoastLedger.get(server, false);
        if (ledger == null || ledger.groups.isEmpty()) return;
        var space = CelestialTravel.space(server.overworld()).orElseThrow();
        var registry = server.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var dimensions = server.levelKeys()
                                 .stream()
                                 .filter(k -> !k.equals(space.dimension()))
                                 .map(ResourceKey::location)
                                 .collect(Collectors.toSet());
        var snapshot = CelestialOrbitalSnapshot.build(
                registry, dimensions, true, GenesisServerConfig.customCelestialSpeedBound());
        drainer = new Handback(server, new CoastTracking(space, ledger, true), ledger, snapshot);
        MinecraftForge.EVENT_BUS.register(drainer);
        drainer.drain();
    }

    public static Runnable startGravity(MinecraftServer server) {
        var integrator = ShipGravityStep.configured();
        if (integrator == null) return null;
        return CelestialTravel.space(server.overworld()).map(level -> {
            var gravity = new ShipOrbitGravity(level, GenesisServerConfig.orbitalGravitySpeedCap(), integrator);
            gravityService = gravity;
            gravity.publish();
            MinecraftForge.EVENT_BUS.register(gravity);
            var listener = ValkyrienSkies.api().getPhysTickEvent().on(event -> {
                synchronized (gravity) {
                    gravity.tick(event);
                    gravity.constrain(event);
                    gravity.capture(event);
                }
            });
            return (Runnable) () -> {
                listener.unregister();
                gravity.navigation.close();
                gravity.coast.close();
                gravityService = null;
                MinecraftForge.EVENT_BUS.unregister(gravity);
            };
        }).orElse(null);
    }

    /// Entities aboard a ship only travel with it, never on their own
    private static void onCelestialTravel(CelestialTravelEvent event) {
        if (isAboardShip(event.rootVehicle())) {
            event.setCanceled(true);
        }
    }

    /// Whether {@code entity} is in a ship, in its shipyard, or standing on one, which Valkyrien Skies is moving it with
    static boolean isAboardShip(Entity entity) {
        return VSGameUtilsKt.isBlockInShipyard(entity.level(), entity.position()) || shipStoodOn(entity) != null;
    }

    /// The id of the ship Valkyrien Skies is moving {@code entity} with, having stood on it lately
    static Long shipStoodOn(Entity entity) {
        if (!(entity instanceof IEntityDraggingInformationProvider provider)) return null;
        EntityDraggingInformation dragging = provider.getDraggingInformation();
        if (dragging.getTicksSinceStoodOnShip() >= EntityDraggingInformation.TICKS_TO_DRAG_ENTITIES) return null;
        return dragging.getLastShipStoodOn();
    }
}
