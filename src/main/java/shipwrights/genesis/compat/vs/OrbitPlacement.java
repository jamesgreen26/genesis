package shipwrights.genesis.compat.vs;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3dc;
import org.joml.Vector3d;
import org.joml.primitives.AABBd;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.world.level.ChunkPos;
import java.util.function.DoubleFunction;
import org.joml.primitives.AABBdc;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

import java.util.function.Predicate;

final class OrbitPlacement {
    private OrbitPlacement() {}

    private static final int MAX_CHECKS = 256;
    private static final int MAX_BLOCKS = 65536;

    static double hullRadius(ServerShip ship) {
        var box = ship.getWorldAABB();
        var p = ship.getTransform().getPositionInWorld();
        return new Vector3d(Math.max(Math.abs(box.minX() - p.x()), Math.abs(box.maxX() - p.x())),
                Math.max(Math.abs(box.minY() - p.y()), Math.abs(box.maxY() - p.y())),
                Math.max(Math.abs(box.minZ() - p.z()), Math.abs(box.maxZ() - p.z())))
                .length();
    }

    record Corridor(List<AABB> cells) {
        Corridor {
            cells = List.copyOf(cells);
        }
        boolean conflicts(Corridor other) {
            return cells.stream().anyMatch(a -> other.cells.stream().anyMatch(a::intersects));
        }
    }

    static Corridor certify(
            double dt, double acceleration, double radius, DoubleFunction<Vector3dc> position, Predicate<AABB> clear) {
        if (!Double.isFinite(dt) || !Double.isFinite(acceleration) || acceleration < 0 || !Double.isFinite(radius)
                || radius < 0)
            return null;
        int[] checks = {MAX_CHECKS};
        var boxes = new ArrayList<AABB>();
        return segment(0, dt, position.apply(0), position.apply(dt), acceleration, radius, position, clear, checks,
                       boxes)
                ? new Corridor(boxes)
                : null;
    }

    private static boolean segment(double a, double b, Vector3dc p, Vector3dc q, double acceleration, double radius,
            DoubleFunction<Vector3dc> path, Predicate<AABB> clear, int[] checks, List<AABB> boxes) {
        if (--checks[0] < 0 || !p.isFinite() || !q.isFinite()) return false;
        double dt = b - a, error = acceleration * dt * dt / 8;
        if (!Double.isFinite(error)) return false;
        double margin = radius + error + 16 * Math.ulp(Math.max(1, Math.max(p.length(), q.length())));
        var box = new AABB(p.x(), p.y(), p.z(), q.x(), q.y(), q.z()).inflate(margin);
        if (clear.test(box)) {
            boxes.add(box);
            return true;
        }
        if (Math.abs(dt) <= 1.0 / 60 || checks[0] <= 1) return false;
        double mid = a + dt / 2;
        if (mid == a || mid == b) return false;
        var r = path.apply(mid);
        return segment(a, mid, p, r, acceleration, radius, path, clear, checks, boxes)
                && segment(mid, b, r, q, acceleration, radius, path, clear, checks, boxes);
    }

    static Corridor line(Vector3dc from, Vector3dc to, double radius, Predicate<AABB> clear) {
        int steps = (int) Math.ceil(from.distance(to) / 16);
        var cells = new ArrayList<AABB>();
        var p = new Vector3d(from);
        for (int i = 0; i < Math.max(1, steps); i++) {
            var q = steps == 0 ? new Vector3d(to) : from.lerp(to, (i + 1.0) / steps, new Vector3d());
            var b = new AABB(p.x, p.y, p.z, q.x, q.y, q.z).inflate(radius);
            if (!clear.test(b)) return null;
            cells.add(b);
            p = q;
        }
        return new Corridor(cells);
    }

    static AABB destination(ServerShip ship, Vector3dc target) {
        AABBdc box = ship.getWorldAABB();
        var p = ship.getTransform().getPositionInWorld();
        return new AABB(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())
                .move(target.x() - p.x(), target.y() - p.y(), target.z() - p.z());
    }

    static boolean clear(ServerLevel level, Set<Long> ignore, String dimension, AABB box) {
        return clear(level, ignore, dimension, box, null);
    }

    static boolean clear(
            ServerLevel level, Set<Long> ignore, String dimension, AABB box, Set<CoastLeases.Column> missing) {
        return clear(box,
                b
                -> {
                    boolean ready = true;
                    int x0 = Math.floorDiv((int) Math.floor(b.minX - 1e-7) - 1, 16);
                    int z0 = Math.floorDiv((int) Math.floor(b.minZ - 1e-7) - 1, 16);
                    int x1 = Math.floorDiv((int) Math.floor(b.maxX + 1e-7) + 1, 16);
                    int z1 = Math.floorDiv((int) Math.floor(b.maxZ + 1e-7) + 1, 16);
                    var border = level.getWorldBorder();
                    if ((long) (x1 - x0 + 1) * (z1 - z0 + 1) > 4096 || b.minX < border.getMinX()
                            || b.maxX > border.getMaxX() || b.minZ < border.getMinZ() || b.maxZ > border.getMaxZ())
                        return false;
                    for (int x = x0; x <= x1; x++)
                        for (int z = z0; z <= z1; z++)
                            if (level.getChunkSource().getChunkNow(x, z) == null) {
                                if (missing == null) return false;
                                ready = false;
                                if (missing.size() < CoastLeases.MAX_COLUMNS)
                                    missing.add(new CoastLeases.Column(level, new ChunkPos(x, z)));
                            }
                    return ready;
                },
                b
                -> level.getBlockCollisions(null, b).iterator().hasNext(),
                b -> {
                    for (var other : VSGameUtilsKt.getShipObjectWorld(level).getAllShips().getIntersecting(
                                 new AABBd(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ), dimension)) {
                        if (ignore.contains(other.getId())) continue;
                        var o = other.getWorldAABB();
                        if (b.intersects(o.minX(), o.minY(), o.minZ(), o.maxX(), o.maxY(), o.maxZ())) return true;
                    }
                    return false;
                });
    }

    static boolean clear(AABB b, Predicate<AABB> loaded, Predicate<AABB> blocks, Predicate<AABB> ships) {
        return Double.isFinite(b.getSize()) && b.getSize() > 0
                && (b.getXsize() + 3) * (b.getYsize() + 3) * (b.getZsize() + 3) <= MAX_BLOCKS && loaded.test(b)
                && !blocks.test(b) && !ships.test(b);
    }
}
