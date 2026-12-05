package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class CoastLeases {
    static final int MAX_COLUMNS = 64;
    private static final int MAX_ACTIVE = 2;
    private static final int TTL = 100;
    private static final int[] DELAYS = {20, 100, 400};
    private static final TicketType<Long> TICKET =
            TicketType.create("genesis_orbital_activation", Long::compareTo, TTL);
    record Column(ServerLevel level, ChunkPos pos) {}
    record Retry(int failures, long after) {
        boolean manual() {
            return failures > DELAYS.length;
        }
    }
    private record Lease(long until, Set<Column> columns) {}
    final Map<Long, Retry> retries;
    private final boolean handback;
    private final Runnable dirty;
    interface Tickets {
        void update(Column column, long group, boolean add);
    }
    private final Tickets tickets;
    CoastLeases(Map<Long, Retry> retries, boolean handback, Runnable dirty) {
        this(retries, handback, dirty, (c, id, add) -> {
            if (add)
                c.level.getChunkSource().addRegionTicket(TICKET, c.pos, 2, id);
            else
                c.level.getChunkSource().removeRegionTicket(TICKET, c.pos, 2, id);
        });
    }
    CoastLeases(Map<Long, Retry> retries, boolean handback, Runnable dirty, Tickets tickets) {
        this.tickets = tickets;
        this.handback = handback;
        this.dirty = dirty;
        this.retries = retries;
    }
    private final Map<Long, Lease> active = new HashMap<>();

    static Retry failed(int prior, long tick) {
        return new Retry(prior + 1, prior < DELAYS.length ? tick + DELAYS[prior] : Long.MAX_VALUE);
    }
    boolean eligible(long id, long tick) {
        var retry = retries.get(id);
        return retry == null || !retry.manual() && retry.after <= tick;
    }
    boolean request(long id, Set<Column> columns, long tick) {
        if (!eligible(id, tick)) return false;
        if (columns.isEmpty() || columns.size() > MAX_COLUMNS) {
            reject(id, tick, "empty or oversized activation region");
            return false;
        }
        var lease = active.get(id);
        if (lease != null && lease.columns.containsAll(columns)) return true;
        if (lease == null && active.size() >= MAX_ACTIVE) return false;
        int used = active.values().stream().mapToInt(l -> l.columns.size()).sum();
        var added = new HashSet<>(columns);
        if (lease != null) added.removeAll(lease.columns);
        if (lease != null && used + added.size() > MAX_COLUMNS) {
            if (used - lease.columns.size() + columns.size() > MAX_COLUMNS) return false;
            used -= lease.columns.size();
            release(id);
            lease = null;
            added = new HashSet<>(columns);
        }
        if (used + added.size() > MAX_COLUMNS) return false;
        var all = lease == null ? new HashSet<Column>() : new HashSet<>(lease.columns);
        try {
            for (var c : added) {
                all.add(c);
                tickets.update(c, id, true);
            }
        } catch (RuntimeException failure) {
            active.put(id, new Lease(tick, all));
            reject(id, tick, failure.toString());
            return false;
        }
        active.put(id, new Lease(lease == null ? tick + TTL : lease.until, Set.copyOf(all)));
        dirty.run();
        return true;
    }
    void tick(long tick) {
        for (var id : Set.copyOf(active.keySet()))
            if (tick >= active.get(id).until) reject(id, tick, "activation expired");
    }
    void reject(long id, long tick, String reason) {
        release(id);
        var next = failed(retries.getOrDefault(id, new Retry(0, 0)).failures, tick);
        if (handback && next.manual()) next = new Retry(DELAYS.length, tick + DELAYS[DELAYS.length - 1]);
        retries.put(id, next);
        dirty.run();
        LogUtils.getLogger().warn("Orbital activation for group {} failed: {}; {}", id, reason,
                next.manual() ? "manual retry required" : "retry after tick " + next.after);
    }
    void release(long id) {
        var lease = active.remove(id);
        if (lease != null) {
            for (var c : lease.columns) tickets.update(c, id, false);
            dirty.run();
        }
    }
    boolean retry(long id) {
        if (retries.remove(id) == null) return false;
        dirty.run();
        return true;
    }
    void clear() {
        for (var id : Set.copyOf(active.keySet())) release(id);
    }
    boolean active(long id) {
        return active.containsKey(id);
    }
    int active() {
        return active.size();
    }
}
