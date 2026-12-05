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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class CoastLedger extends SavedData {
    private static final String KEY = "genesis_ship_orbits";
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
    long next = 1;
    private CompoundTag unreadable;
    final ListTag rejected = new ListTag();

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
        if (schema != 1 && schema != 2)
            throw new IllegalStateException("Unsupported Genesis coast schema " + schema);
        ledger.next = tag.getLong("next");
        if (ledger.next <= 0)
            throw new IllegalStateException("Invalid orbital generation counter");
        if (tag.contains("rejected"))
            for (var item : list(tag, "rejected"))
                ledger.rejected.add(item.copy());
        var used = new HashSet<Long>();
        for (var item : list(tag, "groups")) {
            var t = (CompoundTag) item;
            try {
                if (schema != 2)
                    throw new IllegalStateException("Old record lacks an independently certified global state");
                var g = decode(t);
                if (g.generation() >= ledger.next || g.members().stream().anyMatch(m -> used.contains(m.id())))
                    throw new IllegalStateException("Conflicting orbital ownership");
                g.members().forEach(m -> used.add(m.id()));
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
        for (String k : List.of("generation", "game", "day"))
            require(t, k, Tag.TAG_LONG);
        for (String k : List.of("primary", "dimension", "fingerprint", "mode"))
            require(t, k, Tag.TAG_STRING);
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
        if (!t.contains(key, type))
            throw new IllegalStateException("Missing or mistyped orbital field " + key);
    }
    private static ListTag list(CompoundTag t, String k) {
        require(t, k, Tag.TAG_LIST);
        var entries = (ListTag) t.get(k);
        if (!entries.isEmpty() && entries.getElementType() != Tag.TAG_COMPOUND)
            throw new IllegalStateException("Malformed orbital list " + k);
        return entries;
    }
    private static String optional(CompoundTag t, String key) {
        if (!t.contains(key))
            return null;
        require(t, key, Tag.TAG_STRING);
        if (t.getString(key).isEmpty())
            throw new IllegalStateException("Empty orbital field " + key);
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
        if (unreadable != null)
            return unreadable.copy();
        tag.putInt("schema", 2);
        tag.put("rejected", rejected.copy());
        tag.putLong("next", next);
        var list = new ListTag();
        for (var g : groups.values()) {
            var t = new CompoundTag();
            list.add(t);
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
            if (g.arc.contact() != null)
                t.putString("contact", g.arc.contact());
            if (g.problem != null)
                t.putString("problem", g.problem);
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
        tag.put("groups", list);
        return tag;
    }
}
