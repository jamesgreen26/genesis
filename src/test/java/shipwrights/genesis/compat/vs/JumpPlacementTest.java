package shipwrights.genesis.compat.vs;

import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JumpPlacementTest {
    @Test
    void unknownTerrainAndEitherObstructionPreventPlacement() {
        var hull = new AABB(2, 1, -4, 6, 5, 1);
        assertTrue(JumpPlacement.clear(hull, b -> true, b -> false, b -> false));
        assertFalse(JumpPlacement.clear(hull, b -> false, b -> false, b -> false));
        assertFalse(JumpPlacement.clear(hull, b -> true, b -> b.intersects(new AABB(5, 2, -1, 6, 3, 0)), b -> false));
        assertFalse(JumpPlacement.clear(hull, b -> true, b -> false, b -> b.intersects(new AABB(0, 0, 0, 3, 3, 3))));
    }
}
