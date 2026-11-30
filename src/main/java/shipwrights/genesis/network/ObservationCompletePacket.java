package shipwrights.genesis.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraftforge.network.NetworkEvent;
import shipwrights.genesis.space.CelestialRecords;
import shipwrights.genesis.space.Observation;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/// Sent by the client when its player has kept {@link #celestial} under their spyglass's crosshair for
/// {@link Observation#OBSERVE_TICKS}. The server checks they could have, then records it in the book in their offhand.
public record ObservationCompletePacket(ResourceLocation celestial) {

    /// How much bigger the server takes celestials to be than the client does when checking they're under the
    /// crosshair, as the client's time is smoothed and its player's rotation reaches the server late
    private static final double SERVER_MARGIN = 1.5;

    /// How soon after one record a player can be given another, in ticks. Shorter than an observation, to allow for
    /// the client's ticks not lining up with the server's, but long enough that spamming the packet gets nothing.
    private static final int COOLDOWN_TICKS = Observation.OBSERVE_TICKS / 2;

    /// The game time each player was last given a record
    private static final Map<ServerPlayer, Long> LAST_RECORDED = new WeakHashMap<>();

    public void encode(FriendlyByteBuf buffer) {
        buffer.writeResourceLocation(celestial);
    }

    public static ObservationCompletePacket decode(FriendlyByteBuf buffer) {
        return new ObservationCompletePacket(buffer.readResourceLocation());
    }

    public void handle(Supplier<NetworkEvent.Context> contextSupplier) {
        ObservationCompletePacket packet = this;
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            ServerPlayer player = context.getSender();
            if (player == null) return;
            if (!player.isScoping() || Observation.book(player) != Observation.Book.READY) return;

            long now = player.level().getGameTime();
            Long last = LAST_RECORDED.get(player);
            if (last != null && now - last < COOLDOWN_TICKS) return;

            Observation.Sighting sighting = Observation.sight(player.level(), player.getEyePosition(),
                    player.getViewVector(1f), 0f, SERVER_MARGIN);
            if (sighting == null || !sighting.id().equals(packet.celestial()) || !sighting.largeEnough()) return;

            LAST_RECORDED.put(player, now);
            CelestialRecords.addTo(player.getOffhandItem(), packet.celestial());
            player.level().playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.BOOK_PAGE_TURN,
                    SoundSource.PLAYERS, 1f, 1f);
        });
        context.setPacketHandled(true);
    }
}
