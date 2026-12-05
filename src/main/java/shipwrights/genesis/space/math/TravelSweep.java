package shipwrights.genesis.space.math;

import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.function.DoubleFunction;

public final class TravelSweep {
    public enum Status { CLEAR, ENTRY, UNRESOLVED }
    public record Result(Status status, double time, double certifiedThrough) {
        public Result(Status status,double time) { this(status,time,time); }
    }
    private record Gap(double lower, double upper) {}
    private static final Result CLEAR = new Result(Status.CLEAR, 1);

    private TravelSweep() {}

    public static Result arrival(DoubleFunction<OBB> ship, DoubleFunction<OBB> cube, double reach, double margin, int budget) {
        double scale = Math.max(ship.apply(0).center().length() + ship.apply(0).boundingSphereRadius(),
                cube.apply(0).center().length() + cube.apply(0).boundingSphereRadius()) + reach + margin;
        return search(t -> distance(ship.apply(t), cube.apply(t), margin), reach, budget, 64*Math.ulp(Math.max(1,scale)));
    }

    public static Result departure(DoubleFunction<OBB> ship, double reach, double height, int budget) {
        return search(t -> {
            double top = Double.NEGATIVE_INFINITY;
            for (var p : ship.apply(t).getCorners()) top = Math.max(top, p.y());
            return new Gap(height - top, height - top);
        }, reach, budget, 64*Math.ulp(Math.max(1, Math.abs(height) + reach)));
    }

    private static Result search(DoubleFunction<Gap> gap, double reach, int budget, double resolution) {
        if (!(reach >= 0 && Double.isFinite(reach)) || budget <= 0) return new Result(Status.UNRESOLVED, 0);
        var left = gap.apply(0);
        if (reach == 0) return left.upper < 0 ? new Result(Status.ENTRY, 0) : CLEAR;
        double timeResolution = Math.min(1, Math.sqrt(resolution / reach));
        return interval(gap,reach,new int[]{budget},0,1,left,gap.apply(1),timeResolution,resolution);
    }

    private static Result interval(DoubleFunction<Gap> gap, double reach, int[] budget, double a, double b, Gap left, Gap right,
                                   double timeResolution, double resolution) {
        if (left.upper < 0) return new Result(Status.ENTRY,a);
        double width = b-a;
        if (Math.max(left.lower,right.lower) >= reach*width) return CLEAR;
        if (budget[0]-- <= 0) return new Result(Status.UNRESOLVED,a);
        double mid = a + width/2;
        var m = gap.apply(mid);
        if (m.lower >= reach*Math.max(mid-a,b-mid)) return CLEAR;
        if (width <= timeResolution && (m.upper < 0 || right.upper < 0)) {
            double lo = a, hi = m.upper < 0 ? mid : b;
            while ((hi-lo)*reach > resolution && budget[0]-- > 0) {
                double t = lo+(hi-lo)/2;
                if (t == lo || t == hi) break;
                var point = gap.apply(t);
                if (point.upper < 0) hi=t;
                else {
                    var prefix = interval(gap,reach,budget,lo,t,left,point,timeResolution,resolution);
                    if (prefix.status == Status.ENTRY) return prefix;
                    if (prefix.status == Status.UNRESOLVED) {
                        if (budget[0] > 0 && hi - prefix.time <= timeResolution) return new Result(Status.ENTRY,hi,prefix.certifiedThrough);
                        return prefix;
                    }
                    lo=t;
                    left=point;
                }
            }
            return budget[0] < 0 ? new Result(Status.UNRESOLVED,a) : new Result(Status.ENTRY,hi,lo);
        }
        if (mid == a || mid == b || width*reach <= resolution) return new Result(Status.UNRESOLVED,a);
        var first = interval(gap,reach,budget,a,mid,left,m,timeResolution,resolution);
        return first.status == Status.CLEAR ? interval(gap,reach,budget,mid,b,m,right,timeResolution,resolution) : first;
    }

    public static boolean inside(OBB a, OBB b, double margin) { return distance(a,b,margin).upper < 0; }

    private static Gap distance(OBB a, OBB b, double margin) {
        var delta = a.center().sub(b.center(), new Vector3d());
        double sphere = delta.length() - a.boundingSphereRadius() - b.boundingSphereRadius();
        if (sphere > margin) return new Gap(Math.nextDown(sphere) - margin, Double.POSITIVE_INFINITY);
        if (a.overlapsWith(b)) return new Gap(-margin, -margin);
        return distance(a,b,margin,null);
    }

    public static double separation(OBB hull, OBB cube, Vector3d normal) {
        if (hull.overlapsWith(cube)) {
            var local = cube.orientation().transformInverse(hull.center().sub(cube.center(),new Vector3d()));
            int axis = local.maxComponent();
            normal.zero().setComponent(axis, Math.copySign(1,local.get(axis)));
            cube.orientation().transform(normal);
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            for (var point : hull.getCorners()) low = Math.min(low,normal.dot(point));
            for (var point : cube.getCorners()) high = Math.max(high,normal.dot(point));
            return low-high;
        }
        return distance(hull,cube,0,normal).lower;
    }

    private static Gap distance(OBB a, OBB b, double margin, Vector3d normal) {
        var ac = a.getCorners();
        var bc = b.getCorners();
        var best = new Vector3d(Double.POSITIVE_INFINITY);
        for (var v : ac) nearer(best, v.sub(b.closestPointTo(v), new Vector3d()));
        for (var v : bc) nearer(best, a.closestPointTo(v).sub(v));
        for (int i = 0; i < 8; i++) for (int e = 1; e <= 4; e *= 2) if ((i & e) == 0)
            for (int j = 0; j < 8; j++) for (int f = 1; f <= 4; f *= 2) if ((j & f) == 0)
                nearer(best, edges(ac[i], ac[i + e], bc[j], bc[j + f]));
        double upper = best.length();
        if (!(upper > 0)) return new Gap(-margin, upper - margin);
        var axis = best.div(upper);
        if (normal != null) normal.set(axis);
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
        for (var p : ac) low = Math.min(low, p.sub(b.center(), new Vector3d()).dot(axis));
        for (var p : bc) high = Math.max(high, p.sub(b.center(), new Vector3d()).dot(axis));
        double error = 32 * Math.ulp(Math.max(1, Math.max(a.center().length()+a.boundingSphereRadius(), b.center().length()+b.boundingSphereRadius())));
        return new Gap(low - high - margin - error, upper - margin);
    }

    private static void nearer(Vector3d best, Vector3d candidate) {
        if (candidate.lengthSquared() < best.lengthSquared()) best.set(candidate);
    }

    private static Vector3d edges(Vector3dc a, Vector3dc b, Vector3dc c, Vector3dc d) {
        var u = b.sub(a, new Vector3d());
        var v = d.sub(c, new Vector3d());
        var w = a.sub(c, new Vector3d());
        double uu = u.dot(u), vv = v.dot(v), uv = u.dot(v), uw = u.dot(w), vw = v.dot(w);
        double det = u.cross(v, new Vector3d()).lengthSquared();
        double s = det > 0 ? clamp((uv * vw - vv * uw) / det) : 0;
        double t = vv > 0 ? clamp((uv * s + vw) / vv) : 0;
        if (uu > 0) s = clamp((uv * t - uw) / uu);
        return w.fma(s, u).fma(-t, v);
    }

    private static double clamp(double value) { return Math.max(0, Math.min(1, value)); }
}
