package shipwrights.genesis.space.orbit;

import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.math.OBB;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;

class NavigationPeriodTest {
    @Test
    void closeEllipseAcrossAllViews() {
        var zero = new Vector3d();
        var q = new Quaterniond();
        var system = OrbitalSystem.builder()
                             .add("star", Optional.empty(), 8192, 900, OrbitalSystem.minimumRadius(8, 1))
                             .build();
        var relative = new StateVector(new Vector3d(72.93, 43.07, 35.81), new Vector3d(-3.153, -1.862, 8.598));
        var seed = new NavigationSeed(11, 349, 32, Epoch.ofTicks(177), true, Optional.of("star"), relative);
        var hull = new NavigationForecast.Shape(OBB.createCube(3, q, zero), zero, q, zero);
        var period = OrbitalElements.of(8192, relative).period().orElseThrow();
        for (var zoom : NavigationView.Zoom.values()) {
            var view = new NavigationView(zoom, seed.primary(),
                    new StateVector(zoom == NavigationView.Zoom.LOCAL ? relative.position() : zero, zero),
                    zoom == NavigationView.Zoom.PRIMARY ? 900 : 256, 1.5);
            var path = NavigationForecast.predict(
                    system, CelestialMotion.stationary(zero), seed, hull, List.of(), view, () -> false);
            assertEquals(NavigationForecast.End.PERIOD, path.end(), zoom::toString);
            assertEquals(period, path.points().get(path.points().size() - 1).time(), 1e-10);
            assertTrue(path.points().size() < 160);
            var motion = CelestialMotion.stationary(zero);
            for (int i = 1; i < path.points().size(); i++) {
                var a = path.points().get(i - 1);
                var b = path.points().get(i);
                double t = (a.time() + b.time()) * .5;
                var exact =
                        ((PropagationResult.Success) KeplerPropagator.propagate(8192, relative, t)).state().position();
                var mid = new Vector3d(a.x() + b.x(), a.y() + b.y(), a.z() + b.z()).mul(.5);
                assertTrue(mid.distance(view.position(exact, motion, seed.sky().plus(t))) * view.radius() / view.range()
                        <= 1d / 256);
            }
        }
    }
}
