package shipwrights.genesis.network;

import io.netty.handler.codec.DecoderException;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import shipwrights.genesis.content.navigation.NavigationProjector;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.EventFinder;
import shipwrights.genesis.space.orbit.NavigationForecast;
import shipwrights.genesis.space.orbit.NavigationForecast.Marker;
import shipwrights.genesis.space.orbit.NavigationForecast.End;
import shipwrights.genesis.space.orbit.NavigationForecast.Preview;
import shipwrights.genesis.space.orbit.NavigationForecast.Path;
import shipwrights.genesis.space.orbit.NavigationForecast.Point;

import java.util.ArrayList;
import java.util.Set;
import java.util.Collections;
import java.util.WeakHashMap;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

public record NavigationPacket(ResourceLocation dimension, BlockPos pos, long tick, long ship, Epoch sky,
        boolean cycling, String primary, double range, Path path, NavigationScene scene) {
    public NavigationPacket(ResourceLocation dimension, BlockPos pos, long tick, long ship, Epoch sky, boolean cycling,
            String primary, double range, Path path) {
        this(dimension, pos, tick, ship, sky, cycling, primary, range, path, NavigationScene.EMPTY);
    }
    public static final int MAX_BYTES = 4096;

    public NavigationPacket {
        int header = 82 + scene.reserved() + dimension.toString().getBytes(StandardCharsets.UTF_8).length
                + primary.getBytes(StandardCharsets.UTF_8).length;
        for (var marker : path.markers()) header += 6 + marker.body().getBytes(StandardCharsets.UTF_8).length;
        header += 8 * path.previews().size();
        int limit = Math.max(0, (MAX_BYTES - header) / 16);
        End limitReason = End.PACKET;
        for (int i = 0; i < Math.min(limit, path.points().size()); i++) {
            var pt = path.points().get(i);
            double x = pt.x() / range, y = pt.y() / range, z = pt.z() / range;
            double error =
                    scene.diameter() / 2d * Math.hypot(Math.hypot(x - (float) x, .45 * (y - (float) y)), z - (float) z);
            if (!(error <= 1.0 / 256)) {
                limit = i;
                limitReason = End.PRECISION;
                break;
            }
        }
        int count = limit;
        if (path.points().size() > limit)
            path = new Path(path.points().subList(0, limit),
                    path.markers().stream().filter(marker -> marker.point() < count).toList(), limitReason,
                    path.previews().stream().filter(p -> p.point() < count).toList());
    }

    public void encode(FriendlyByteBuf b) {
        scene.encode(b);
        b.writeResourceLocation(dimension);
        b.writeBlockPos(pos);
        b.writeLong(tick)
                .writeLong(ship)
                .writeDouble(sky.approximate())
                .writeDouble(sky.remainder())
                .writeBoolean(cycling);
        b.writeUtf(primary, 128);
        b.writeDouble(range);
        b.writeEnum(path.end());
        b.writeVarInt(path.points().size());
        for (var p : path.points())
            b.writeInt((int) Math.round(p.time() * 1000))
                    .writeFloat((float) (p.x() / range))
                    .writeFloat((float) (p.y() / range))
                    .writeFloat((float) (p.z() / range));
        b.writeVarInt(path.previews().size());
        for (var p : path.previews())
            b.writeShort(p.point() | (p.start() ? 256 : 0)).writeShort(p.x()).writeShort(p.y()).writeShort(p.z());
        b.writeVarInt(path.markers().size());
        for (var m : path.markers()) {
            b.writeVarInt(m.point());
            b.writeEnum(m.kind());
            b.writeUtf(m.body(), 128);
        }
    }

    public static NavigationPacket decode(FriendlyByteBuf b) {
        if (b.readableBytes() > MAX_BYTES) throw new DecoderException("Navigation frame too large");
        var scene = NavigationScene.decode(b);
        var dim = b.readResourceLocation();
        var pos = b.readBlockPos();
        long tick = b.readLong(), ship = b.readLong();
        var sky = Epoch.restore(b.readDouble(), b.readDouble());
        boolean cycling = b.readBoolean();
        String primary = b.readUtf(128);
        double range = b.readDouble();
        var end = b.readEnum(End.class);
        if (!(range > 0 && Double.isFinite(range))) throw new DecoderException("Invalid range");
        int size = b.readVarInt();
        if (size < 0 || size > NavigationForecast.MAX_POINTS) throw new DecoderException("Invalid point count");
        var points = new ArrayList<Point>(size);
        double previous = 0;
        for (int i = 0; i < size; i++) {
            double t = b.readInt() / 1000d, x = b.readFloat() * range, y = b.readFloat() * range,
                   z = b.readFloat() * range;
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || t < previous
                    || t > NavigationForecast.HORIZON)
                throw new DecoderException("Invalid path point");
            points.add(new Point(t, x, y, z));
            previous = t;
        }
        int previewCount = b.readVarInt();
        if (previewCount < 0 || previewCount > NavigationForecast.MAX_POINTS - size)
            throw new DecoderException("Invalid preview count");
        var previews = new ArrayList<Preview>(previewCount);
        for (int i = 0; i < previewCount; i++) {
            int index = b.readUnsignedShort();
            if (index >= 512 || (index & 255) >= size) throw new DecoderException("Invalid preview point");
            previews.add(new Preview(index & 255, (index & 256) != 0, b.readShort(), b.readShort(), b.readShort()));
        }
        int count = b.readVarInt();
        if (count < 0 || count > NavigationForecast.MAX_EVENTS) throw new DecoderException("Invalid event count");
        var markers = new ArrayList<Marker>(count);
        for (int i = 0; i < count; i++) {
            int point = b.readVarInt();
            if (point < 0 || point >= size) throw new DecoderException("Invalid marker");
            markers.add(new Marker(point, b.readEnum(EventFinder.Kind.class), b.readUtf(128)));
        }
        return new NavigationPacket(
                dim, pos, tick, ship, sky, cycling, primary, range, new Path(points, markers, end, previews), scene);
    }

    public void handle(Supplier<NetworkEvent.Context> ctx) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> Client.receive(this, ctx.get()));
    }

    static final class Client {
        private static final Set<NavigationProjector> frames = Collections.newSetFromMap(new WeakHashMap<>());
        static void clear() {
            for (var p : frames) {
                p.frame = null;
                p.previous = null;
            }
            frames.clear();
        }
        static void receive(NavigationPacket packet, NetworkEvent.Context ctx) {
            var mc = Minecraft.getInstance();
            var level = mc.level;
            if (level == null || mc.getConnection() == null
                    || mc.getConnection().getConnection() != ctx.getNetworkManager()
                    || !level.dimension().location().equals(packet.dimension)
                    || !OrbitalMode.enabled(level.registryAccess().registryOrThrow(Celestial.REGISTRY_KEY))
                    || !level.hasChunkAt(packet.pos))
                return;
            if (level.getBlockEntity(packet.pos) instanceof NavigationProjector p
                    && (p.frame == null || packet.tick >= p.frame.tick())) {
                frames.add(p);
                p.previous = p.frame;
                p.frame = packet;
                p.received = level.getGameTime();
            }
        }
    }
}
