package shipwrights.genesis.network;

import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import shipwrights.genesis.GenesisMod;

public final class GenesisNetwork {
    private static final String PROTOCOL_VERSION = "7";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            GenesisMod.id("main"), () -> PROTOCOL_VERSION, PROTOCOL_VERSION::equals, PROTOCOL_VERSION::equals);

    private GenesisNetwork() {
    }

    public static void register() {
        CHANNEL.messageBuilder(NavigationPacket.class, 3, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(NavigationPacket::encode).decoder(NavigationPacket::decode)
                .consumerMainThread(NavigationPacket::handle).add();
        CHANNEL.messageBuilder(CelestialTravelPacket.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(CelestialTravelPacket::encode)
                .decoder(CelestialTravelPacket::decode)
                .consumerMainThread(CelestialTravelPacket::handle)
                .add();
        CHANNEL.messageBuilder(ObservationCompletePacket.class, 1, NetworkDirection.PLAY_TO_SERVER)
                .encoder(ObservationCompletePacket::encode)
                .decoder(ObservationCompletePacket::decode)
                .consumerMainThread(ObservationCompletePacket::handle)
                .add();
        CHANNEL.messageBuilder(OrbitalModePacket.class, 2, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(OrbitalModePacket::encode)
                .decoder(OrbitalModePacket::decode)
                .consumerMainThread(OrbitalModePacket::handle)
                .add();
    }

    public static void sendTo(ServerPlayer player, Object packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void sendToServer(Object packet) {
        CHANNEL.sendToServer(packet);
    }
}
