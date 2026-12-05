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
            ledger.groups.put(
                    id, new CoastLedger.Group(id, "space", "test", arc, state, 15, 40, true, 1, List.of(member), 3, null));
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
    void exactEpochAndRecoveryStateRoundTrip() {
        var decoded = CoastLedger.read(fixture());
        var g = decoded.groups.get(1L);
        assertNotNull(g);
        assertEquals(Epoch.at(450).plus(1e-17), g.arc().epoch());
        assertEquals(new Vector3d(123, 4, 5), g.global().position());
        assertEquals(new Vector3d(0, 6, 0), g.global().velocity());
    }
}
