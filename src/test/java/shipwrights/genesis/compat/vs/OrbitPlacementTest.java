package shipwrights.genesis.compat.vs;

import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;
import org.joml.Vector3d;
import java.util.function.DoubleFunction;
import org.joml.Vector3dc;

import static org.junit.jupiter.api.Assertions.*;

class OrbitPlacementTest {
    @Test
    void unknownTerrainAndEitherObstructionPreventPlacement() {
        var hull = new AABB(2, 1, -4, 6, 5, 1);
        assertTrue(OrbitPlacement.clear(hull, b -> true, b -> false, b -> false));
        assertFalse(OrbitPlacement.clear(hull, b -> false, b -> false, b -> false));
        assertFalse(OrbitPlacement.clear(hull, b -> true, b -> b.intersects(new AABB(5, 2, -1, 6, 3, 0)), b -> false));
        assertFalse(OrbitPlacement.clear(hull, b -> true, b -> false, b -> b.intersects(new AABB(0, 0, 0, 3, 3, 3))));
    }
    @Test
    void curvedMidpointAndUnknownCellsBlockBothDirections() {
        DoubleFunction<Vector3dc> arc = t -> new Vector3d(20 * Math.cos(t), 0, 20 * Math.sin(t));
        var wall = new AABB(-1, -1, 18, 1, 1, 22);
        assertNull(OrbitPlacement.certify(Math.PI, 20, 1, arc, b -> !b.intersects(wall)));
        assertNull(OrbitPlacement.certify(-Math.PI, 20, 1, t -> arc.apply(Math.PI + t), b -> !b.intersects(wall)));
        assertNotNull(OrbitPlacement.certify(Math.PI, 20, 1, arc, b -> !b.intersects(new AABB(-1, -1, -1, 1, 1, 1))));
        assertNull(OrbitPlacement.certify(1000, 20, 1, arc, b -> false));
    }
}
