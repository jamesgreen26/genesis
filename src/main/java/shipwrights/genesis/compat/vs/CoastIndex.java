package shipwrights.genesis.compat.vs;

import net.minecraft.world.phys.AABB;
import org.joml.Vector3dc;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class CoastIndex {
    private static final int CELL = 128;
    private static final int MAX_CELLS = 64;
    private static final int MAX_VISITS = 256;
    record Span(long from, long until, AABB bounds) {}
    record Query(boolean complete, Set<Long> groups) {}
    private record Cell(int x, int y, int z) {}
    private record Entry(Span span, List<Cell> cells) {}
    private final Map<Long, Entry> groups = new HashMap<>();
    private final Map<Cell, Set<Long>> buckets = new HashMap<>();
    private final TreeMap<Long, Set<Long>> expires = new TreeMap<>();
    private final TreeMap<Long, Set<Long>> starts = new TreeMap<>();
    private final Set<Long> unknown = new HashSet<>();
    void track(long id) {
        unknown.add(id);
    }
    void invalidate() {
        unknown.addAll(groups.keySet());
    }
    Set<Long> missing(long self, long from, long until) {
        var ids = new HashSet<>(unknown);
        starts.tailMap(from, false).values().forEach(ids::addAll);
        expires.headMap(until, false).values().forEach(ids::addAll);
        ids.remove(self);
        return ids;
    }
    private final Set<Long> overflow = new HashSet<>();

    static Span envelope(
            long from, long until, Vector3dc position, Vector3dc velocity, double acceleration, double radius) {
        if (until < from || !position.isFinite() || !velocity.isFinite() || !(acceleration >= 0) || !(radius >= 0))
            throw new IllegalArgumentException("Invalid orbital envelope");
        double dt = (until - from) / 20.0;
        var p = position;
        var q = position.fma(dt, velocity, new Vector3d());
        double margin =
                radius + 0.5 * acceleration * dt * dt + 16 * Math.ulp(Math.max(1, Math.max(p.length(), q.length())));
        return new Span(from, until, new AABB(p.x(), p.y(), p.z(), q.x(), q.y(), q.z()).inflate(margin));
    }
    void put(long group, Span span) {
        remove(group);
        starts.computeIfAbsent(span.from, k -> new HashSet<>()).add(group);
        expires.computeIfAbsent(span.until, k -> new HashSet<>()).add(group);
        var keys = cells(span.bounds);
        groups.put(group, new Entry(span, keys));
        if (keys.isEmpty())
            overflow.add(group);
        else
            for (var k : keys) buckets.computeIfAbsent(k, i -> new HashSet<>()).add(group);
    }
    AABB bounds(long id) {
        var e = groups.get(id);
        return e == null ? null : e.span.bounds;
    }
    void remove(long id) {
        unknown.remove(id);
        var e = groups.remove(id);
        if (e == null) return;
        overflow.remove(id);
        var start = starts.get(e.span.from);
        start.remove(id);
        if (start.isEmpty()) starts.remove(e.span.from);
        var exp = expires.get(e.span.until);
        exp.remove(id);
        if (exp.isEmpty()) expires.remove(e.span.until);
        for (var k : e.cells) {
            var set = buckets.get(k);
            set.remove(id);
            if (set.isEmpty()) buckets.remove(k);
        }
    }
    Query query(long group, Span span) {
        var ids = new HashSet<Long>();
        var seen = new HashSet<Long>();
        var keys = cells(span.bounds);
        if (keys.isEmpty()) {
            if (!Double.isFinite(span.bounds.getSize())) return new Query(false, Set.of());
            for (var entry : buckets.entrySet()) {
                var cell = entry.getKey();
                double x = (double) cell.x * CELL, y = (double) cell.y * CELL, z = (double) cell.z * CELL;
                if (span.bounds.intersects(x, y, z, x + CELL, y + CELL, z + CELL)) seen.addAll(entry.getValue());
            }
        } else
            for (var key : keys) {
                var bucket = buckets.get(key);
                if (bucket != null) seen.addAll(bucket);
            }
        seen.addAll(overflow);
        for (long other : seen) {
            match(group, span, ids, other);
            if (ids.size() == MAX_VISITS) return new Query(false, Set.copyOf(ids));
        }
        return new Query(true, Set.copyOf(ids));
    }
    private void match(long id, Span query, Set<Long> matched, long other) {
        if (id == other) return;
        var candidate = groups.get(other).span;
        if (query.from <= candidate.until && candidate.from <= query.until && query.bounds.intersects(candidate.bounds))
            matched.add(other);
    }
    private static List<Cell> cells(AABB b) {
        if (!Double.isFinite(b.getSize())) return List.of();
        int x0 = cell(b.minX), y0 = cell(b.minY), z0 = cell(b.minZ), x1 = cell(b.maxX), y1 = cell(b.maxY),
            z1 = cell(b.maxZ);
        long x = 1L + x1 - x0, y = 1L + y1 - y0, z = 1L + z1 - z0;
        if (x > MAX_CELLS || y > MAX_CELLS || z > MAX_CELLS || x * y * z > MAX_CELLS || x1 == Integer.MAX_VALUE
                || y1 == Integer.MAX_VALUE || z1 == Integer.MAX_VALUE)
            return List.of();
        var result = new ArrayList<Cell>((int) (x * y * z));
        for (int i = x0; i <= x1; i++)
            for (int j = y0; j <= y1; j++)
                for (int k = z0; k <= z1; k++) result.add(new Cell(i, j, k));
        return result;
    }
    private static int cell(double value) {
        return (int) Math.floor(value / CELL);
    }
}
