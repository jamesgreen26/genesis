package shipwrights.genesis.space;

import com.mojang.logging.LogUtils;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.compat.Compat;
import shipwrights.genesis.compat.vs.VsCompat;
import shipwrights.genesis.config.GenesisServerConfig;
import shipwrights.genesis.network.GenesisNetwork;
import shipwrights.genesis.network.OrbitalModePacket;

import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID)
public final class OrbitalMode {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile Registry<Celestial> enabledServerRegistry;
    private static volatile Registry<Celestial> enabledClientRegistry;
    private static volatile CelestialOrbitalSnapshot snapshot;

    private static Runnable stopGravity;

    private OrbitalMode() {
    }

    /// Offline and editor registries always use authored periods.
    public static boolean enabled(Registry<Celestial> registry) {
        return registry != null && (registry == enabledServerRegistry || registry == enabledClientRegistry);
    }

    static OrbitalModePacket loginPacket() {
        return new OrbitalModePacket(enabledServerRegistry != null);
    }

    public static Optional<CelestialOrbitalSnapshot> snapshot() {
        return Optional.ofNullable(snapshot);
    }

    static void setServerMode(Registry<Celestial> registry, boolean enabled) {
        enabledServerRegistry = enabled ? registry : null;
        if (!enabled) snapshot = null;
    }

    public static void setClientMode(Registry<Celestial> registry, boolean enabled) {
        enabledClientRegistry = enabled ? registry : null;
    }

    static void clearServerMode() {
        enabledServerRegistry = null;
        snapshot = null;
    }

    @SubscribeEvent
    public static void onServerAboutToStart(ServerAboutToStartEvent event) {
        setServerMode(event.getServer().registryAccess().registryOrThrow(Celestial.REGISTRY_KEY),
                GenesisServerConfig.orbitalMechanics());
    }

    @SubscribeEvent
    public static void onServerStarting(ServerStartingEvent event) {
        rebuild(event.getServer());
        if (snapshot == null && Compat.isVsLoaded()) VsCompat.handBack(event.getServer());
        startGravityIfEnabled(() -> {
            if (Compat.isVsLoaded()) stopGravity = VsCompat.startGravity(event.getServer());
        });
    }

    static void startGravityIfEnabled(Runnable register) {
        if (snapshot != null) register.run();
    }

    @SubscribeEvent
    public static void onDatapackSync(OnDatapackSyncEvent event) {
        if (event.getPlayer() == null) {
            rebuild(event.getPlayerList().getServer());
        } else {
            GenesisNetwork.sendTo(event.getPlayer(), loginPacket());
        }
    }

    private static void rebuild(MinecraftServer server) {
        var registry = server.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY);
        var dimensions = server.levelKeys().stream().map(ResourceKey::location)
                .filter(id -> !id.equals(GenesisMod.SPACE)).collect(Collectors.toSet());
        rebuild(registry, dimensions, GenesisServerConfig.customCelestialSpeedBound());
    }

    static void rebuild(Registry<Celestial> registry, Set<ResourceLocation> dimensions, double customSpeedBound) {
        if (enabledServerRegistry == null) return;
        setServerMode(registry, true);
        var rebuilt = CelestialOrbitalSnapshot.build(registry, dimensions, true, customSpeedBound);
        snapshot = rebuilt;
        rebuilt.warnings().forEach(warning -> LOGGER.warn("{}", warning));
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        if (stopGravity != null) {
            stopGravity.run();
            stopGravity = null;
        }
        clearServerMode();
    }
}
