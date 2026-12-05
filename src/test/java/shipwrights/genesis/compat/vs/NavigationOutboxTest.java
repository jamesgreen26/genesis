package shipwrights.genesis.compat.vs;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.network.NavigationPacket;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.NavigationForecast.Path;
import shipwrights.genesis.space.orbit.NavigationForecast.Point;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NavigationOutboxTest {
    private static NavigationPacket packet(BlockPos pos, int stamp, boolean clear) {
        return new NavigationPacket(ResourceLocation.parse("genesis:space"), pos, stamp, 1, Epoch.at(0), true, "", 1,
                new Path(clear ? List.of() : List.of(new Point(0, 0, 0, 0)), List.of(), clear));
    }
    @Test
    void priorityAndCoalescingPreservePendingResults() {
        var box = new NavigationTracking.Outbox();
        var a = BlockPos.ZERO;
        var b = a.above();
        box.offer(packet(a, 1, false));
        box.offer(packet(b, 2, false));
        var clear = packet(a, 3, true);
        box.offer(clear);
        var fresh = packet(a, 4, false);
        box.offer(fresh);
        assertSame(clear, box.next());
        assertSame(clear, box.next());
        box.delivered(clear, 7);
        assertEquals(12, box.nextSend);
        assertEquals(b, box.next().pos());
        box.delivered(box.next(), 12);
        assertSame(fresh, box.next());
        box.delivered(fresh, 17);
        assertNull(box.next());
    }
}
