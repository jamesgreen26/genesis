package shipwrights.genesis.network;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkEvent;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.OrbitalMode;

import java.util.function.Supplier;

/// Forge syncs the SERVER config file at login, which may already contain next restart's setting.
public record OrbitalModePacket(boolean enabled) {
    public void encode(FriendlyByteBuf buffer) {
        buffer.writeBoolean(enabled);
    }

    public static OrbitalModePacket decode(FriendlyByteBuf buffer) {
        return new OrbitalModePacket(buffer.readBoolean());
    }

    public void handle(Supplier<NetworkEvent.Context> context) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> Client.receive(context.get().getNetworkManager(), enabled));
    }

    @Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, value = Dist.CLIENT)
    public static final class Client {
        private static void receive(Connection connection, boolean enabled) {
            var listener = Minecraft.getInstance().getConnection();
            if (listener != null && listener.getConnection() == connection) {
                NavigationPacket.Client.clear();
                OrbitalMode.setClientMode(listener.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY), enabled);
            }
        }

        @SubscribeEvent
        public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
            NavigationPacket.Client.clear();
            OrbitalMode.setClientMode(null, false);
        }
    }
}
