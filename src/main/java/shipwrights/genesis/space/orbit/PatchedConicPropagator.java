package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import shipwrights.genesis.space.orbit.EventFinder.Event;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class PatchedConicPropagator {
    private PatchedConicPropagator() {}

    public enum Status { COMPLETE, MINIMUM_RADIUS, ARRIVAL, DEFERRED, FAILURE }

    public record Result(Status status, Optional<String> primary, StateVector state, Epoch epoch,
                         List<Event> events, String diagnostic) {
        public Result { events = List.copyOf(events); }

        public double time() { return epoch.approximate(); }
    }

    /// An empty primary denotes the global inertial frame.
    public static Result advance(OrbitalSystem system, CelestialMotion motion, Optional<String> primary,
                                 StateVector state, double t0, double t1, int budget) {
        if (!Double.isFinite(t0) || !Double.isFinite(t1)) return new Result(Status.FAILURE, primary, state, Epoch.at(0), List.of(), "Nonfinite epoch");
        return advance(system, motion, primary, state, Epoch.at(t0), Epoch.at(t1), budget);
    }

    public static Result advance(OrbitalSystem system, CelestialMotion motion, Optional<String> primary,
                                 StateVector state, Epoch t0, Epoch t1, int budget) {
        var work = new EventFinder.Budget(budget);
        List<Event> events = new ArrayList<>();
        Epoch time = t0;
        while (true) {
            EventFinder.Result step = EventFinder.next(system, motion, primary, state, time, t1, work);
            if (step instanceof EventFinder.Clear clear) {
                return new Result(Status.COMPLETE, primary, clear.state(), clear.epoch(), events, "");
            }
            if (step instanceof EventFinder.Deferred deferred) {
                return new Result(Status.DEFERRED, primary, deferred.state(), deferred.epoch(), events, "");
            }
            if (step instanceof EventFinder.Failure failure) {
                return new Result(Status.FAILURE, primary, failure.state(), failure.epoch(), events, failure.diagnostic());
            }
            Event event = ((EventFinder.Found) step).event();
            state = event.state();
            time = event.epoch();
            events.add(event);
            if (event.kind() == EventFinder.Kind.MINIMUM_RADIUS) {
                return new Result(Status.MINIMUM_RADIUS, primary, state, time, events, "");
            }
            if (event.kind() == EventFinder.Kind.ARRIVAL) {
                return new Result(Status.ARRIVAL, primary, state, time, events, "");
            }
            StateVector relative;
            Optional<String> next;
            try {
                StateVector global = translate(state, motion, primary, time, 1);
                next = event.kind() == EventFinder.Kind.ENTRY ? Optional.of(event.body())
                        : EventFinder.afterExit(system, motion, event, global);
                if (next.equals(primary)) return new Result(Status.FAILURE, primary, state, time, events, "Inconsistent SOI hierarchy at crossing");
                relative = translate(global, motion, next, time, -1);
                if (!relative.isFinite()) throw new ArithmeticException("Nonfinite frame transform");
            } catch (ArithmeticException failure) {
                return new Result(Status.FAILURE, primary, state, time, events, failure.getMessage());
            }
            primary = next;
            state = relative;
            if (time.equals(t1)) return new Result(Status.COMPLETE, primary, state, time, events, "");
        }
    }

    private static StateVector translate(StateVector state, CelestialMotion motion, Optional<String> primary, Epoch t, int sign) {
        if (primary.isEmpty()) return state;
        String id = primary.get();
        return new StateVector(new Vector3d(state.position()).fma(sign, motion.position(id, t)),
                new Vector3d(state.velocity()).fma(sign, motion.velocity(id, t)));
    }
}
