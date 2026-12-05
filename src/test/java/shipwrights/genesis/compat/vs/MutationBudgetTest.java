package shipwrights.genesis.compat.vs;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MutationBudgetTest {
    @Test
    void atomicOverrunAndUrgentWorkBothBecomeDebt() {
        var budget = new MutationBudget(4);
        budget.begin(1);
        budget.charge(11);
        assertEquals(7, budget.debt());
        budget.begin(1);
        assertFalse(budget.ordinary());
        budget.begin(2);
        budget.charge(3);
        assertEquals(6, budget.debt());
        budget.begin(3);
        assertFalse(budget.ordinary());
        budget.begin(4);
        assertTrue(budget.ordinary());
    }
}
