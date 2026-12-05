package shipwrights.genesis.space.orbit;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

class NavigationViewTest {
    private final StateVector zero = new StateVector(new Vector3d(), new Vector3d());
    @Test
    void compressedViewKeepsDirectionAndScaleEndpoints() {
        var view = new NavigationView(NavigationView.Zoom.SYSTEM, Optional.of("star"), zero, 3200, 1.5);
        var centre = new Vector3d(10000, 20, -3000);
        var motion = CelestialMotion.stationary(centre);
        var time = Epoch.ofTicks(10);
        for (double r : new double[] {0, 1, 100, 1600, 3200}) {
            var d = new Vector3d(2, 3, 6).mul(r / 7);
            var p = view.position(new Vector3d(centre).add(d), motion, time);
            assertEquals(3200 * Math.log1p(r / 100) / Math.log(33), p.length(), 1e-10);
            if (r > 0) assertEquals(0, p.normalize().distance(d.normalize()), 1e-10);
        }
    }
    @Test
    void changingPhysicalSizeDoesNotChangeViewRange() {
        assertEquals(128, NavigationView.stableRange(124, 128));
        assertEquals(128, NavigationView.stableRange(63, 128));
        assertEquals(32, NavigationView.stableRange(32, 128));
        var anchor = new StateVector(new Vector3d(50, 0, 10), new Vector3d());
        for (double r : new double[] {1, 1.5, 3}) {
            var view = new NavigationView(NavigationView.Zoom.LOCAL, Optional.of("planet"), anchor, 32, r);
            var p = view.position(
                    new Vector3d(185, 0, 10), CelestialMotion.stationary(new Vector3d(128, 0, 0)), Epoch.at(0));
            assertEquals(new Vector3d(7, 0, 0), p);
        }
    }
}
