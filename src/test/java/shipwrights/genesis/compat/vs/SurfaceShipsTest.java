package shipwrights.genesis.compat.vs;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurfaceShipsTest {
    @Test
    void missingSpaceCallbacksCannotReenableAnOldBody() {
        var surface = new SurfaceShips();
        surface.landed(4);
        surface.landed(5);
        surface.reconcile(id -> id == 4);
        assertTrue(surface.contains(4));
        assertFalse(surface.contains(5));
        surface.reconcile(id -> true);
        assertTrue(surface.contains(4));
        surface.launched(4);
        assertFalse(surface.contains(4));
    }
}
