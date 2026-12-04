package shipwrights.genesis.space.orbit;

import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TravelFrameTest {
    @Test
    void movingTiltedFrame() {
        var frame = new TravelFrame(new Vector3d(120, 70, -50), new Vector3d(9, -4, 6), new Vector3d(0, 2, 1));
        var position = new Vector3d(123, 75, -43);
        var launch = new Quaterniond().rotationZ(Math.PI / 2);
        var land = launch.conjugate(new Quaterniond());
        var local = new Vector3d(4, 3, 2);
        var global = new Vector3d(15, 3, 2);
        var spin = new Vector3d(-3, 6, 3);
        assertEquals(0, frame.launchVelocity(launch, position, local).distance(global), 1e-12);
        assertEquals(0, frame.landVelocity(land, position, global).distance(local), 1e-12);
        assertEquals(0, frame.launchSpin(launch, local).distance(spin), 1e-12);
        assertEquals(0, frame.landSpin(land, spin).distance(local), 1e-12);
    }
}
