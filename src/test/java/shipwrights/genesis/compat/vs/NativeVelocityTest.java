package shipwrights.genesis.compat.vs;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativeVelocityTest {
    @Test
    void independentAxisRepairKeepsThePlaneAndTheCap() {
        var step = new ShipGravityStep(8, true);
        var pos = new Vector3d(0, 0, 1e7);
        var pre = new Vector3d(1, 1, 0);
        var desired = new Vector3d(1, 0, 1);
        var result = step.nativeCommand(pos, pre, desired, 10000, 1.0 / 60, Math.sqrt(2), (v, q) -> v.x() >= 1);
        assertTrue(result.velocity().x() >= 1);
        assertTrue(result.velocity().length() <= Math.sqrt(2));
        assertTrue(result.velocity().distance(desired) < 1e-5);
    }
}
