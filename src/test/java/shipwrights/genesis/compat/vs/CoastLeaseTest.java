package shipwrights.genesis.compat.vs;

import org.junit.jupiter.api.Test;
import net.minecraft.world.level.ChunkPos;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CoastLeaseTest {
    @Test
    void retriesAreBoundedAndUseGameTime() {
        long now = 1;
        int failures = 0;
        for (long delay : new long[] {20, 100, 400}) {
            var r = CoastLeases.failed(failures, now);
            assertFalse(r.manual());
            assertEquals(now + delay, r.after());
            now = r.after();
            failures = r.failures();
        }
        assertTrue(CoastLeases.failed(failures, now).manual());
    }
    @Test
    void proofWindowsRotateWithoutLeaksAndHandbackNeverRequiresManualRetry() {
        var held = new HashSet<CoastLeases.Column>();
        var retries = new HashMap<Long, CoastLeases.Retry>();
        var dirty = new AtomicInteger();
        var leases = new CoastLeases(retries, true, dirty::incrementAndGet, (c, id, add) -> {
            if (add)
                assertTrue(held.add(c));
            else
                assertTrue(held.remove(c));
            assertTrue(held.size() <= CoastLeases.MAX_COLUMNS);
        });
        long tick = 0;
        for (int pass = 0; pass < 8; pass++) {
            for (int window = 0; window < 4; window++) {
                var cols = new HashSet<CoastLeases.Column>();
                for (int n = 0; n < 40; n++) cols.add(new CoastLeases.Column(null, new ChunkPos(window * 40 + n, 0)));
                int before = dirty.get();
                assertTrue(leases.request(1, cols, tick));
                assertTrue(dirty.get() > before);
                assertEquals(cols, held);
            }
            leases.tick(tick + 100);
            assertTrue(held.isEmpty());
            var retry = retries.get(1L);
            assertFalse(retry.manual());
            tick = retry.after();
            assertFalse(leases.eligible(1, tick - 1));
            assertTrue(leases.eligible(1, tick));
        }
        int before = dirty.get();
        assertTrue(leases.retry(1));
        assertTrue(dirty.get() > before);
        assertTrue(retries.isEmpty());
    }
}
