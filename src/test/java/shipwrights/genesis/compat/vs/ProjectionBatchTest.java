package shipwrights.genesis.compat.vs;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ProjectionBatchTest {
    static class Move implements ProjectionBatch.Member {
        boolean moved, fail, stuck;
        public void write(boolean rollback) {
            if (rollback && stuck) throw new IllegalStateException();
            moved = !rollback;
            if (fail && !rollback) throw new IllegalStateException();
        }
        public boolean matches(boolean rollback) {
            return moved != rollback;
        }
    }
    @Test
    void failureAfterMutationRestoresEvenThrowingMember() {
        var a = new Move();
        var b = new Move();
        b.fail = true;
        assertThrows(IllegalStateException.class, () -> ProjectionBatch.apply(List.of(a, b)));
        assertFalse(a.moved);
        assertFalse(b.moved);
    }
    @Test
    void incompleteCompensationReportsPartial() {
        var a = new Move();
        var b = new Move();
        a.stuck = true;
        b.fail = true;
        assertThrows(ProjectionBatch.Partial.class, () -> ProjectionBatch.apply(List.of(a, b)));
        assertTrue(a.moved);
    }
}
