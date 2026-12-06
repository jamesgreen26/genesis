package shipwrights.genesis.network;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.EventFinder;
import shipwrights.genesis.space.orbit.NavigationForecast;
import shipwrights.genesis.space.orbit.NavigationForecast.Marker;
import shipwrights.genesis.space.orbit.NavigationForecast.Path;
import shipwrights.genesis.space.orbit.NavigationForecast.Point;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NavigationPacketTest {
    @Test
    void fullPacketTrimsOnlyTheTailToWireBudget() {
        var points = new ArrayList<Point>();
        var markers = new ArrayList<Marker>();
        for (int i = 0; i < NavigationForecast.MAX_POINTS; i++) points.add(new Point(i + .0004, 1.25, 2.5, 5));
        for (int i = 0; i < NavigationForecast.MAX_EVENTS; i++)
            markers.add(new Marker(i, EventFinder.Kind.ENTRY, "b".repeat(128)));
        var frame = new NavigationPacket(ResourceLocation.parse("genesis:space"), BlockPos.ZERO, 420, 35,
                Epoch.ofTicks(Long.MAX_VALUE), true, "a".repeat(128), 20, new Path(points, markers, false));
        var bytes = new FriendlyByteBuf(Unpooled.buffer());
        try {
            frame.encode(bytes);
            assertTrue(bytes.readableBytes() <= NavigationPacket.MAX_BYTES);
            var copy = NavigationPacket.decode(bytes);
            assertEquals(frame.sky(), copy.sky());
            assertTrue(copy.path().truncated());
            assertEquals(NavigationForecast.End.PACKET, copy.path().end());
            assertEquals(markers, copy.path().markers());
            for (int i = 0; i < copy.path().points().size(); i++) {
                var p = copy.path().points().get(i);
                assertEquals(points.get(i).time(), p.time(), .0005);
                assertEquals(1.25, p.x());
                assertEquals(2.5, p.y());
                assertEquals(5, p.z());
            }
        } finally {
            bytes.release();
        }
    }

    @Test
    void previewSegmentsSurviveTheWireWithTheirHandoffIndex() {
        var points = List.of(new Point(0, 0, 0, 0), new Point(1, 2, 3, 4), new Point(2, 4, 5, 6));
        var preview = List.of(new NavigationForecast.Preview(1, true, (short) 123, (short) -93, (short) 5),
                new NavigationForecast.Preview(2, false, (short) 200, (short) -90, (short) 6));
        var path = new Path(points, List.of(new Marker(1, EventFinder.Kind.ENTRY, "moon")),
                NavigationForecast.End.HORIZON, preview);
        var packet = new NavigationPacket(
                ResourceLocation.parse("genesis:space"), BlockPos.ZERO, 1, 1, Epoch.at(0), true, "star", 10, path);
        var bytes = new FriendlyByteBuf(Unpooled.buffer());
        try {
            packet.encode(bytes);
            assertEquals(preview, NavigationPacket.decode(bytes).path().previews());
        } finally {
            bytes.release();
        }
    }

    @Test
    void oversizedPayloadRejectedBeforeReadingHeader() {
        var bytes = new FriendlyByteBuf(Unpooled.buffer());
        try {
            bytes.writeZero(NavigationPacket.MAX_BYTES + 1);
            assertThrows(DecoderException.class, () -> NavigationPacket.decode(bytes));
        } finally {
            bytes.release();
        }
    }
}
