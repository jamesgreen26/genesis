package shipwrights.genesis.space.client;

import org.joml.Vector3d;
import org.joml.Vector3dc;

final class OrreryRibbon {
    interface Quads {
        void draw(Vector3dc a, Vector3dc b, Vector3dc c, Vector3dc d);
    }
    interface ShadedQuads {
        void draw(Vector3dc a, Vector3dc b, Vector3dc c, Vector3dc d, double startAlpha, double endAlpha);
    }
    record Clip(Vector3d a, Vector3d b, boolean exit) {}

    private record Segment(Vector3d a, Vector3d b, Vector3d direction, double length, Vector3d[] offsets,
            Vector3d[] start, Vector3d[] end, double startAlpha, double endAlpha) {}

    private final Vector3dc eye;
    private final ShadedQuads quads;
    private final double width;
    private Segment first, previous;

    OrreryRibbon(Vector3dc eye, double width, Quads quads) {
        this(eye, width, (a, b, c, d, lo, hi) -> quads.draw(a, b, c, d));
    }

    OrreryRibbon(Vector3dc eye, double width, ShadedQuads quads) {
        this.eye = eye;
        this.width = width;
        this.quads = quads;
    }

    static Clip clip(Vector3dc a, Vector3dc b, double radius) {
        var dir = b.sub(a, new Vector3d());
        double length = dir.lengthSquared();
        if (!(length > 0)) return null;
        double t = -a.dot(dir) / length;
        double delta = radius * radius - a.fma(t, dir, new Vector3d()).lengthSquared();
        if (!(delta > 0)) return null;
        double h = Math.sqrt(delta / length), lo = Math.max(0, t - h), hi = Math.min(1, t + h);
        if (!(lo < hi)) return null;
        return new Clip(lo == 0 ? new Vector3d(a) : a.fma(lo, dir, new Vector3d()),
                hi == 1 ? new Vector3d(b) : a.fma(hi, dir, new Vector3d()), hi < 1);
    }

    void add(Vector3dc a, Vector3dc b) {
        add(a, b, 1, 1);
    }

    void add(Vector3dc a, Vector3dc b, double startAlpha, double endAlpha) {
        var start = new Vector3d(a).mul(1, .45, 1);
        var end = new Vector3d(b).mul(1, .45, 1);
        var dir = end.sub(start, new Vector3d());
        double length = dir.length();
        if (!(length > 0)) return;
        dir.div(length);
        var mid = start.lerp(end, .5, new Vector3d()).sub(eye);
        if (mid.lengthSquared() > 0) mid.normalize();
        var side = dir.cross(mid, new Vector3d());
        if (side.lengthSquared() < 1e-12) dir.cross(0, 1, 0, side);
        if (side.lengthSquared() < 1e-12) dir.cross(1, 0, 0, side);
        side.normalize(width);
        var offsets = new Vector3d[] {side.negate(new Vector3d()), side};
        var s = new Segment(start, end, dir, length, offsets, stations(start, offsets), stations(end, offsets),
                startAlpha, endAlpha);
        if (previous != null && !connected(previous, s)) end();
        if (first == null)
            first = s;
        else {
            join(previous, s);
            if (previous != first) emit(previous);
        }
        previous = s;
    }

    private static Vector3d[] stations(Vector3d p, Vector3d[] offsets) {
        var out = new Vector3d[offsets.length];
        for (int i = 0; i < out.length; i++) out[i] = p.add(offsets[i], new Vector3d());
        return out;
    }

    private static boolean connected(Segment a, Segment b) {
        return a.offsets.length == b.offsets.length && a.b.distanceSquared(b.a) < 1e-10;
    }

    private void join(Segment from, Segment to) {
        for (int i = 0; i < from.offsets.length; i++) {
            var f = from.offsets[i];
            var t = to.offsets[i];
            if (f.dot(to.direction) < 0) continue;
            double a = f.lengthSquared(), b = t.lengthSquared(), c = f.dot(t), det = a * b - c * c;
            var m = det <= 1e-9 * a * b ? f.lerp(t, .5, new Vector3d())
                                        : f.mul(b * (a - c) / det, new Vector3d()).fma(a * (b - c) / det, t);
            double max = Math.min(from.length, to.length);
            if (m.lengthSquared() > max * max) m.normalize(max);
            from.end[i] = to.start[i] = m.add(from.b);
        }
        for (int i = 0; i + 1 < from.end.length; i++)
            quads.draw(from.end[i], from.end[i + 1], to.start[i + 1], to.start[i], from.endAlpha, to.startAlpha);
    }
    private void emit(Segment s) {
        for (int i = 0; i + 1 < s.start.length; i++)
            quads.draw(s.start[i], s.start[i + 1], s.end[i + 1], s.end[i], s.startAlpha, s.endAlpha);
    }
    void close() {
        if (previous != null && previous != first && connected(previous, first)) join(previous, first);
        end();
    }
    void end() {
        if (first != null) emit(first);
        if (previous != null && previous != first) emit(previous);
        first = previous = null;
    }
}
