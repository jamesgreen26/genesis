package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import shipwrights.genesis.space.orbit.CoastArc;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.StateVector;

import java.util.ArrayList;
import java.util.ArrayDeque;
import net.minecraft.world.phys.AABB;
import java.nio.file.Files;
import java.io.IOException;
import net.minecraft.world.level.storage.LevelResource;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.NavigableMap;
import java.util.HashMap;
import java.util.Optional;

final class CoastLedger extends SavedData {
    static final String KEY = "genesis_ship_orbits";
    enum Mode { COASTING, PENDING }
    record Member(long id, Vector3dc offset, Quaterniondc rotation, Vector3dc spin, Vector3dc residual) {}
    record Group(long generation, String dimension, String fingerprint, CoastArc arc, StateVector global, long game,
            long day, boolean cycling, double rate, List<Member> members, double radius, String problem) {
        Group {
            members = List.copyOf(members);
        }
        Mode mode() {
            return problem != null || arc.contact() != null ? Mode.PENDING : Mode.COASTING;
        }
        long id() {
            return members.get(0).id();
        }
        Group quarantine(String reason) {
            return new Group(
                    generation, dimension, fingerprint, arc, global, game, day, cycling, rate, members, radius, reason);
        }
    }
    final Map<Long, Group> groups = new LinkedHashMap<>();
    record Clock(long game, long day, boolean cycling, Epoch sky, boolean jump) {}
    final NavigableMap<Long, Clock> clock = new TreeMap<>();
    final Map<Long, Group> projections = new HashMap<>();
    final Map<Long, Long> projectedThrough = new HashMap<>();
    final Map<Long, Group> arrivals = new HashMap<>();
    final Map<Long, Long> cursors = new HashMap<>();
    final Map<Long, CoastLeases.Retry> retries = new HashMap<>();
    final Map<Long, CoastLeases.Retry> handbackRetries = new HashMap<>();
    long serial;
    long next = 1;
    private CompoundTag unreadable;
    final ListTag rejected = new ListTag();

    record Reservation(long group, String dimension, long from, long until, OrbitPlacement.Corridor corridor) {}
    final ArrayDeque<Reservation> reservations = new ArrayDeque<>();

    long verifiedSerial() {
        long verified = serial;
        for (long id : groups.keySet()) {
            verified = Math.min(
                    verified, Math.min(cursors.getOrDefault(id, serial), projectedThrough.getOrDefault(id, serial)));
        }
        return verified;
    }

    void trimClock() {
        trimClock(serial);
    }

    void trimClock(long oldestFrame) {
        long verified = Math.min(oldestFrame, verifiedSerial());
        if (!clock.isEmpty() && clock.firstKey() < verified) {
            clock.headMap(verified, false).clear();
            setDirty();
        }
    }

    void removeAfterHandback(MinecraftServer server) {
        if (!groups.isEmpty()) throw new IllegalStateException("Unfinished orbital handback");
        if (!rejected.isEmpty()) {
            setDirty();
            return;
        }
        try {
            Files.deleteIfExists(server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(KEY + ".dat"));
            server.overworld().getDataStorage().set(KEY, null);
        } catch (IOException failure) {
            setDirty();
            LogUtils.getLogger().warn("Could not remove empty orbital ledger", failure);
        }
    }
    static CoastLedger get(MinecraftServer server, boolean create) {
        var storage = server.overworld().getDataStorage();
        var ledger = create ? storage.computeIfAbsent(CoastLedger::read, CoastLedger::new, KEY)
                            : storage.get(CoastLedger::read, KEY);
        if (ledger != null && ledger.unreadable != null)
            throw new IllegalStateException("Unreadable Genesis orbital ledger; original data preserved");
        return ledger;
    }

    static CoastLedger read(CompoundTag tag) {
        try {
            return load(tag);
        } catch (RuntimeException invalid) {
            LogUtils.getLogger().error("Invalid Genesis orbital ledger", invalid);
            var ledger = new CoastLedger();
            ledger.unreadable = tag.copy();
            return ledger;
        }
    }

    private static CoastLedger load(CompoundTag tag) {
        var ledger = new CoastLedger();
        require(tag, "schema", Tag.TAG_INT);
        require(tag, "next", Tag.TAG_LONG);
        int schema = tag.getInt("schema");
        if (schema != 1 && schema != 2 && schema != 3)
            throw new IllegalStateException("Unsupported Genesis coast schema " + schema);
        ledger.next = tag.getLong("next");
        if (ledger.next <= 0) throw new IllegalStateException("Invalid orbital generation counter");
        if (tag.contains("rejected"))
            for (var item : list(tag, "rejected")) ledger.rejected.add(item.copy());
        if (schema == 3) {
            require(tag, "serial", Tag.TAG_LONG);
            ledger.serial = tag.getLong("serial");
            for (var entry : list(tag, "clock")) {
                var c = (CompoundTag) entry;
                for (String k : List.of("n", "game", "day")) require(c, k, Tag.TAG_LONG);
                require(c, "cycling", Tag.TAG_BYTE);
                require(c, "jump", Tag.TAG_BYTE);
                long n = c.getLong("n");
                if (n <= 0 || n > ledger.serial
                        || ledger.clock.put(n,
                                   new Clock(c.getLong("game"), c.getLong("day"), c.getBoolean("cycling"),
                                           Epoch.restore(number(c, "epoch"), number(c, "tail")), c.getBoolean("jump")))
                                != null)
                    throw new IllegalStateException("Invalid orbital clock journal");
            }
        }
        if (tag.contains("reservations")) {
            for (var entry : list(tag, "reservations")) {
                var r = (CompoundTag) entry;
                require(r, "group", Tag.TAG_LONG);
                require(r, "dimension", Tag.TAG_STRING);
                require(r, "from", Tag.TAG_LONG);
                require(r, "until", Tag.TAG_LONG);
                if (r.getLong("until") < r.getLong("from")) throw new IllegalStateException("Reversed reservation");
                var cells = new ArrayList<AABB>();
                for (var cell : list(r, "cells")) {
                    var c = (CompoundTag) cell;
                    cells.add(new AABB(number(c, "x0"), number(c, "y0"), number(c, "z0"), number(c, "x1"),
                            number(c, "y1"), number(c, "z1")));
                }
                ledger.reservations.add(new Reservation(r.getLong("group"), r.getString("dimension"), r.getLong("from"),
                        r.getLong("until"), new OrbitPlacement.Corridor(cells)));
            }
        }
        var used = new HashSet<Long>();
        for (var item : list(tag, "groups")) {
            var t = (CompoundTag) item;
            try {
                if (schema < 2)
                    throw new IllegalStateException("Old record lacks an independently certified global state");
                var g = decode(t);
                if (g.generation() >= ledger.next || g.members().stream().anyMatch(m -> used.contains(m.id())))
                    throw new IllegalStateException("Conflicting orbital ownership");
                g.members().forEach(m -> used.add(m.id()));
                if (schema == 3) {
                    require(t, "cursor", Tag.TAG_LONG);
                    long cursor = t.getLong("cursor");
                    if (cursor < 0 || cursor > ledger.serial) throw new IllegalStateException("Invalid orbital cursor");
                    ledger.cursors.put(g.id(), cursor);
                    if (t.contains("handbackFailures")) {
                        require(t, "handbackFailures", Tag.TAG_INT);
                        require(t, "handbackAfter", Tag.TAG_LONG);
                        ledger.handbackRetries.put(g.id(),
                                new CoastLeases.Retry(t.getInt("handbackFailures"), t.getLong("handbackAfter")));
                    }
                    if (t.contains("failures")) {
                        require(t, "failures", Tag.TAG_INT);
                        require(t, "after", Tag.TAG_LONG);
                        ledger.retries.put(g.id(), new CoastLeases.Retry(t.getInt("failures"), t.getLong("after")));
                    }
                }
                if (t.contains("projection")) {
                    require(t, "projection", Tag.TAG_COMPOUND);
                    require(t, "projectedThrough", Tag.TAG_LONG);
                    var projected = decode(t.getCompound("projection"));
                    if (projected.generation() != g.generation() || projected.id() != g.id())
                        throw new IllegalStateException("Invalid previous orbital projection");
                    ledger.projections.put(g.id(), projected);
                    long through = t.getLong("projectedThrough");
                    if (through < 0 || through > ledger.serial)
                        throw new IllegalStateException("Invalid placement cursor");
                    ledger.projectedThrough.put(g.id(), through);
                }
                if (t.contains("arrival")) {
                    require(t, "arrival", Tag.TAG_COMPOUND);
                    var witness = decode(t.getCompound("arrival"));
                    if (witness.generation() != g.generation() || witness.id() != g.id()
                            || witness.arc().contact() == null)
                        throw new IllegalStateException("Invalid arrival witness");
                    ledger.arrivals.put(g.id(), witness);
                }
                ledger.groups.put(g.id(), g);
            } catch (RuntimeException invalid) {
                ledger.rejected.add(t.copy());
                LogUtils.getLogger().error("Rejected orbital group (members {}): {}. Preserved raw NBT in rejected; VS "
                                + "retains its stored projection. Restore a valid save to recover the orbit.",
                        t.get("members"), invalid.getMessage());
                ledger.setDirty();
            }
        }
        return ledger;
    }

    private static Group decode(CompoundTag t) {
        for (String k : List.of("generation", "game", "day")) require(t, k, Tag.TAG_LONG);
        for (String k : List.of("primary", "dimension", "fingerprint", "mode")) require(t, k, Tag.TAG_STRING);
        require(t, "cycling", Tag.TAG_BYTE);
        if (t.getByte("cycling") != 0 && t.getByte("cycling") != 1)
            throw new IllegalStateException("Invalid cycling flag");
        var members = new ArrayList<Member>();
        var ids = new HashSet<Long>();
        for (var entry : list(t, "members")) {
            var m = (CompoundTag) entry;
            require(m, "id", Tag.TAG_LONG);
            long id = m.getLong("id");
            var rotation = new Quaterniond(number(m, "qx"), number(m, "qy"), number(m, "qz"), number(m, "qw"));
            if (!ids.add(id) || Math.abs(rotation.lengthSquared() - 1) > 1e-5)
                throw new IllegalStateException("Invalid member " + id);
            members.add(new Member(id, vector(m, "offset"), rotation, vector(m, "spin"), vector(m, "residual")));
        }
        String primary = t.getString("primary");
        var arc = new CoastArc(Epoch.restore(number(t, "epoch"), number(t, "tail")),
                primary.isEmpty() ? Optional.empty() : Optional.of(primary),
                new StateVector(vector(t, "position"), vector(t, "velocity")), optional(t, "contact"));
        var g = new Group(t.getLong("generation"), t.getString("dimension"), t.getString("fingerprint"), arc,
                new StateVector(vector(t, "globalPosition"), vector(t, "globalVelocity")), t.getLong("game"),
                t.getLong("day"), t.getBoolean("cycling"), number(t, "rate"), members, number(t, "radius"),
                optional(t, "problem"));
        if (members.isEmpty() || g.dimension().isEmpty() || g.fingerprint().isEmpty() || g.generation() <= 0
                || g.radius() < 0 || g.rate() < 0 || !g.mode().name().equals(t.getString("mode")))
            throw new IllegalStateException("Invalid orbital group");
        return g;
    }
    private static void require(CompoundTag t, String key, int type) {
        if (!t.contains(key, type)) throw new IllegalStateException("Missing or mistyped orbital field " + key);
    }
    private static ListTag list(CompoundTag t, String k) {
        require(t, k, Tag.TAG_LIST);
        var entries = (ListTag) t.get(k);
        if (!entries.isEmpty() && entries.getElementType() != Tag.TAG_COMPOUND)
            throw new IllegalStateException("Malformed orbital list " + k);
        return entries;
    }
    private static String optional(CompoundTag t, String key) {
        if (!t.contains(key)) return null;
        require(t, key, Tag.TAG_STRING);
        if (t.getString(key).isEmpty()) throw new IllegalStateException("Empty orbital field " + key);
        return t.getString(key);
    }
    private static double number(CompoundTag tag, String key) {
        if (!tag.contains(key, Tag.TAG_DOUBLE) || !Double.isFinite(tag.getDouble(key)))
            throw new IllegalStateException("Invalid orbit field " + key);
        return tag.getDouble(key);
    }
    private static Vector3d vector(CompoundTag t, String k) {
        return new Vector3d(number(t, k + "X"), number(t, k + "Y"), number(t, k + "Z"));
    }
    private static void vector(CompoundTag t, String k, Vector3dc v) {
        t.putDouble(k + "X", v.x());
        t.putDouble(k + "Y", v.y());
        t.putDouble(k + "Z", v.z());
    }
    @Override
    public CompoundTag save(CompoundTag tag) {
        if (unreadable != null) return unreadable.copy();
        tag.putInt("schema", 3);
        tag.putLong("serial", serial);
        var journal = new ListTag();
        tag.put("clock", journal);
        clock.forEach((n, c) -> {
            var entry = new CompoundTag();
            entry.putLong("n", n);
            entry.putLong("game", c.game);
            entry.putLong("day", c.day);
            entry.putBoolean("cycling", c.cycling);
            entry.putBoolean("jump", c.jump);
            entry.putDouble("epoch", c.sky.approximate());
            entry.putDouble("tail", c.sky.remainder());
            journal.add(entry);
        });
        var holds = new ListTag();
        for (var reservation : reservations) {
            var r = new CompoundTag();
            r.putLong("group", reservation.group());
            r.putString("dimension", reservation.dimension());
            r.putLong("from", reservation.from());
            r.putLong("until", reservation.until());
            var cells = new ListTag();
            for (var box : reservation.corridor().cells()) {
                var c = new CompoundTag();
                c.putDouble("x0", box.minX);
                c.putDouble("y0", box.minY);
                c.putDouble("z0", box.minZ);
                c.putDouble("x1", box.maxX);
                c.putDouble("y1", box.maxY);
                c.putDouble("z1", box.maxZ);
                cells.add(c);
            }
            r.put("cells", cells);
            holds.add(r);
        }
        tag.put("reservations", holds);
        tag.put("rejected", rejected.copy());
        tag.putLong("next", next);
        var list = new ListTag();
        for (var g : groups.values()) {
            var t = new CompoundTag();
            list.add(t);
            encode(t, g);
            var projected = projections.get(g.id());
            if (projected != null) {
                var entry = new CompoundTag();
                encode(entry, projected);
                t.put("projection", entry);
                t.putLong("projectedThrough", projectedThrough.getOrDefault(g.id(), serial));
            }
            var witness = arrivals.get(g.id());
            if (witness != null) {
                var entry = new CompoundTag();
                encode(entry, witness);
                t.put("arrival", entry);
            }
            t.putLong("cursor", cursors.getOrDefault(g.id(), serial));
            var handbackRetry = handbackRetries.get(g.id());
            if (handbackRetry != null) {
                t.putInt("handbackFailures", handbackRetry.failures());
                t.putLong("handbackAfter", handbackRetry.after());
            }
            var retry = retries.get(g.id());
            if (retry != null) {
                t.putInt("failures", retry.failures());
                t.putLong("after", retry.after());
            }
        }
        tag.put("groups", list);
        return tag;
    }
    private static void encode(CompoundTag t, Group g) {
        t.putLong("generation", g.generation);
        t.putString("dimension", g.dimension);
        t.putString("mode", g.mode().name());
        t.putString("fingerprint", g.fingerprint);
        t.putLong("game", g.game);
        t.putLong("day", g.day);
        t.putBoolean("cycling", g.cycling);
        t.putDouble("rate", g.rate);
        vector(t, "globalPosition", g.global.position());
        vector(t, "globalVelocity", g.global.velocity());
        t.putDouble("epoch", g.arc.epoch().approximate());
        t.putDouble("tail", g.arc.epoch().remainder());
        t.putString("primary", g.arc.primary().orElse(""));
        vector(t, "position", g.arc.relative().position());
        vector(t, "velocity", g.arc.relative().velocity());
        t.putDouble("radius", g.radius);
        if (g.arc.contact() != null) t.putString("contact", g.arc.contact());
        if (g.problem != null) t.putString("problem", g.problem);
        var members = new ListTag();
        t.put("members", members);
        for (var m : g.members) {
            var x = new CompoundTag();
            members.add(x);
            x.putLong("id", m.id);
            vector(x, "offset", m.offset);
            vector(x, "spin", m.spin);
            vector(x, "residual", m.residual);
            x.putDouble("qx", m.rotation.x());
            x.putDouble("qy", m.rotation.y());
            x.putDouble("qz", m.rotation.z());
            x.putDouble("qw", m.rotation.w());
        }
    }
}
