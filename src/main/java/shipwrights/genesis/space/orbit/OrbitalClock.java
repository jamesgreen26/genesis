package shipwrights.genesis.space.orbit;

import java.util.ArrayDeque;

public final class OrbitalClock {
    public static final double MAX_LEAD = 0.05;
    public static final double MAX_LAG = 0.1;

    public record Publication(long day, boolean cycling) {
        public boolean jumpFrom(Publication previous) {
            if (previous == null || day == previous.day) return false;
            return previous.day == Long.MAX_VALUE || day != previous.day + 1 || !cycling && !previous.cycling;
        }
    }

    public static final class Jumps {
        public record Request(Publication previous, Publication next, long issued, long gameIssued) {}

        private final ArrayDeque<Request> queued = new ArrayDeque<>();
        private Publication seen;

        public Request observe(Publication next, long issued, long gameIssued) {
            if (next.jumpFrom(seen)) queued.addLast(new Request(seen, next, issued, gameIssued));
            seen = next;
            return queued.peekFirst();
        }

        public void complete(Request request) {
            if (queued.removeFirst() != request) throw new IllegalStateException("Out-of-order day-time jump");
        }

        public void reset() { queued.clear(); seen = null; }
    }

    private Epoch next;
    private Epoch frozen;
    private Epoch certifiedBase;
    private long certifiedDay;

    public record Step(Epoch start, Epoch end, double rate) {
        public CelestialMotion motion(CelestialMotion source) {
            return rate == 1 ? source : new ClockedMotion(source, start, rate);
        }
    }

    public void reset() { next = null; frozen = null; certifiedBase = null; }

    public void moveBase(Publication previous, Publication target) {
        Epoch base = certifiedBase == null ? Epoch.ofTicks(previous.day()) : certifiedBase;
        long day = certifiedBase == null ? previous.day() : certifiedDay;
        restart(base.plus(Epoch.ofTicks(target.day()).since(Epoch.ofTicks(day))), target);
    }

    public void restart(Epoch certified, Publication publication) {
        next = certified;
        frozen = publication.cycling() ? null : certified;
        certifiedBase = certified;
        certifiedDay = publication.day();
    }

    public Step sample(Publication publication, double dt) {
        Epoch base = Epoch.ofTicks(publication.day);
        if (publication.cycling) frozen = null;
        else if (frozen != null) return new Step(frozen, frozen, 0);
        double lead = next == null || !publication.cycling ? 0 : Math.max(-MAX_LAG, Math.min(MAX_LEAD, next.since(base)));
        Epoch start = base.plus(lead);
        double span = publication.cycling ? Math.min(dt, Math.max(0, MAX_LEAD - lead)) : 0;
        next = start.plus(span);
        return new Step(start, next, span / dt);
    }
}
