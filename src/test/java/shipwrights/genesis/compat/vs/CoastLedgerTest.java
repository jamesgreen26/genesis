package shipwrights.genesis.compat.vs;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.orbit.CoastArc;
import shipwrights.genesis.space.orbit.Epoch;
import shipwrights.genesis.space.orbit.StateVector;

import java.util.List;
import net.minecraft.world.phys.AABB;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class CoastLedgerTest {
    private static CompoundTag fixture() {
        var ledger = new CoastLedger();
        ledger.next = 3;
        for (long id = 1; id <= 2; id++) {
            var state = new StateVector(new Vector3d(123, 4, 5), new Vector3d(0, 6, 0));
            var member = new CoastLedger.Member(id, new Vector3d(), new Quaterniond(), new Vector3d(), new Vector3d());
            var arc = new CoastArc(Epoch.at(450).plus(1e-17), Optional.empty(), state, null);
            ledger.groups.put(id,
                    new CoastLedger.Group(id, "space", "test", arc, state, 15, 40, true, 1, List.of(member), 3, null));
        }
        return ledger.save(new CompoundTag());
    }
    private static void rejects(Consumer<CompoundTag> edit) {
        var tag = fixture();
        var bad = tag.getList("groups", Tag.TAG_COMPOUND).getCompound(0);
        edit.accept(bad);
        var decoded = CoastLedger.read(tag);
        assertEquals(1, decoded.groups.size());
        assertTrue(decoded.groups.containsKey(2L));
        assertEquals(bad, decoded.rejected.getCompound(0));
        var again = CoastLedger.read(decoded.save(new CompoundTag()));
        assertEquals(decoded.rejected, again.rejected);
    }
    @Test
    void everyRequiredFieldHasAnExactType() {
        for (String field : List.of("generation", "dimension", "fingerprint", "mode", "epoch", "tail", "game", "day",
                     "cycling", "rate", "primary", "globalPositionX", "globalVelocityY", "members", "radius")) {
            rejects(t -> t.remove(field));
            rejects(t -> t.putInt(field, 1));
        }
        rejects(t -> t.putInt("contact", 0));
        rejects(t -> t.putByte("cycling", (byte) 2));
    }
    @Test
    void malformedMemberListsArePreservedAndIsolated() {
        rejects(t -> {
            var wrong = new ListTag();
            wrong.add(StringTag.valueOf("not a member"));
            t.put("members", wrong);
        });
        rejects(t -> t.put("members", new ListTag()));
        rejects(t -> t.getList("members", Tag.TAG_COMPOUND).getCompound(0).remove("id"));
        rejects(t -> t.getList("members", Tag.TAG_COMPOUND).getCompound(0).putDouble("qx", Double.NaN));
    }
    @Test
    void delayedProjectionAndIncidentRetainSignedPublicationsAndReservationsAcrossSave() {
        var ledger = CoastLedger.read(fixture());
        var g = ledger.groups.get(1L);
        ledger.groups.put(1L, g.quarantine("Partial orbital projection"));
        ledger.projections.put(1L, g);
        ledger.projectedThrough.put(1L, 12L);
        ledger.cursors.put(1L, 200L);
        ledger.cursors.put(2L, 200L);
        ledger.serial = 200;
        for (long n = 1; n <= 200; n++) {
            long day = n <= 50 ? n : n <= 120 ? 200 + n : n - 40;
            ledger.clock.put(n, new CoastLedger.Clock(100 + n, day, true, Epoch.ofTicks(day), n == 51 || n == 121));
        }
        var corridor = new OrbitPlacement.Corridor(List.of(new AABB(1, 2, 3, 4, 5, 6)));
        ledger.reservations.add(new CoastLedger.Reservation(2, "space", 20, 30, corridor));
        ledger.trimClock();
        var saved = CoastLedger.read(ledger.save(new CompoundTag()));
        assertEquals(12L, saved.clock.firstKey());
        assertEquals(g, saved.projections.get(1L));
        assertEquals("Partial orbital projection", saved.groups.get(1L).problem());
        assertEquals(ledger.reservations.getFirst(), saved.reservations.getFirst());
        var remaining = saved.clock.tailMap(saved.projectedThrough.get(1L), false);
        assertEquals(188, remaining.size());
        assertEquals(List.of(51L, 121L),
                remaining.entrySet().stream().filter(e -> e.getValue().jump()).map(e -> e.getKey()).toList());
        assertEquals(Epoch.ofTicks(251), remaining.get(51L).sky());
        assertEquals(Epoch.ofTicks(81), remaining.get(121L).sky());
    }

    @Test
    void exactEpochAndRecoveryStateRoundTrip() {
        var decoded = CoastLedger.read(fixture());
        var g = decoded.groups.get(1L);
        assertNotNull(g);
        assertEquals(Epoch.at(450).plus(1e-17), g.arc().epoch());
        assertEquals(new Vector3d(123, 4, 5), g.global().position());
        assertEquals(new Vector3d(0, 6, 0), g.global().velocity());
    }
}
