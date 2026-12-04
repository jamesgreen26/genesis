package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.orbit.SurfaceVelocity.Plane;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceVelocityTest {
    @Test
    void rejectsNonfiniteInputsAndHandlesScaledNearlyParallelNormals() {
        assertFalse(SurfaceVelocity.safe(new Vector3d(Double.NaN), List.of()));
        assertThrows(IllegalArgumentException.class, () -> SurfaceVelocity.closest(new Vector3d(Double.NaN), List.of(), 10));
        assertThrows(IllegalArgumentException.class, () -> new Plane(new Vector3d(1, 0, 0), Double.NaN));
        var planes = List.of(new Plane(new Vector3d(1, 0, 0), 1), new Plane(new Vector3d(-1e6, 1e-5, 0), -1e6 + 1e-5));
        var v = SurfaceVelocity.closest(new Vector3d(), planes, 10);
        assertTrue(SurfaceVelocity.safe(v, planes));
        assertEquals(1, v.y, 1e-4);
    }

    @Test
    void planeAndSphereAreBothActive() {
        var planes = List.of(new Plane(new Vector3d(1, 0, 0), 9.99));
        var result = SurfaceVelocity.closest(new Vector3d(0, 10, 0), planes, 10);
        assertEquals(9.99, result.x, 1e-10);
        assertEquals(Math.sqrt(100 - 9.99 * 9.99), result.y, 1e-10);
        assertEquals(10, result.length(), 1e-10);
    }

    @Test
    void nearlyOpposedPlanesAndNegativeOffsetDoNotDisappear() {
        var n = new Vector3d(-1, 0.0001, 0).normalize();
        var planes = List.of(new Plane(new Vector3d(1, 0, 0), 1), new Plane(n, -0.9999));
        var result = SurfaceVelocity.closest(new Vector3d(-3, -3, 0), planes, 10);
        assertEquals(1, result.x, 1e-9);
        assertEquals((-0.9999 - n.x) / n.y, result.y, 1e-8);
        assertTrue(SurfaceVelocity.safe(result, planes));
        assertFalse(SurfaceVelocity.safe(new Vector3d(2, 0, 0), planes));
    }
}
