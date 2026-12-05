package shipwrights.genesis.compat.vs;

import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class CoastIndexTest {
    @Test
    void crossingBetweenEndpointsAndNegativeCells() {
        var index = new CoastIndex();
        index.put(1, CoastIndex.envelope(0, 40, new Vector3d(-180, -2, 0), new Vector3d(90, 0, 0), 0, 2));
        var b = CoastIndex.envelope(0, 40, new Vector3d(-90, -2, 90), new Vector3d(0, 0, -90), 0, 2);
        assertEquals(Set.of(1L), index.query(2, b).groups());
        assertTrue(index.query(2, new CoastIndex.Span(41, 42, b.bounds())).groups().isEmpty());
        index.remove(1);
        assertTrue(index.query(2, b).groups().isEmpty());
    }
    @Test
    void saturationNeverReturnsAnEmptyAllClear() {
        var index = new CoastIndex();
        var span = new CoastIndex.Span(10, 50, new AABB(1, 1, 1, 2, 2, 2));
        for (int i = 0; i < 1000; i++) index.put(i, span);
        var result = index.query(-1, span);
        assertFalse(result.complete());
        assertTrue(result.groups().size() <= 256);
    }
    @Test
    void largeQueriesVisitOccupiedCellsAndCountDistinctGroups() {
        var index = new CoastIndex();
        var repeated = new CoastIndex.Span(1, 10, new AABB(0, 0, 0, 480, 480, 480));
        for (long i = 1; i <= 8; i++) index.put(i, repeated);
        assertTrue(index.query(0, repeated).complete());
        var large = new CoastIndex.Span(1, 10, new AABB(-100000, 2, 2, 100000, 3, 3));
        var result = index.query(0, large);
        assertTrue(result.complete());
        assertEquals(8, result.groups().size());
        assertTrue(index.query(0, new CoastIndex.Span(1, 10, large.bounds().move(0, 900, 0))).groups().isEmpty());
    }
}
