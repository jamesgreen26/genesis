package shipwrights.genesis.space.orbit;

import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.math.TravelSweep.Result;
import shipwrights.genesis.space.orbit.NavigationForecast.Arrivals;

import static org.junit.jupiter.api.Assertions.*;
import static shipwrights.genesis.space.math.TravelSweep.Status.ENTRY;
import static shipwrights.genesis.space.math.TravelSweep.Status.UNRESOLVED;

class NavigationArrivalTest {
    @Test
    void simultaneousCertifiedContactsHaveStableIdentity() {
        for (boolean reverse : new boolean[] {true, false}) {
            var arrivals = new Arrivals(1);
            arrivals.add(reverse ? "b" : "a", new Result(ENTRY, .5, .5), 1);
            assertEquals(.5, arrivals.limit());
            arrivals.add(reverse ? "a" : "b", new Result(ENTRY, 1, 1), arrivals.limit());
            assertEquals("a", arrivals.first().id());
        }
    }

    @Test
    void overlappingUnequalBracketsDoNotAssertWhichShipArrivesFirst() {
        var arrivals = new Arrivals(1);
        arrivals.add("a", new Result(ENTRY, .5, .47), 1);
        arrivals.add("b", new Result(ENTRY, .98, .96), arrivals.limit());
        assertNull(arrivals.first());
        assertEquals(.47, arrivals.certifiedThrough());
    }

    @Test
    void uncertaintyAfterAnEarlierContactDoesNotDiscardIt() {
        var arrivals = new Arrivals(1);
        arrivals.add("far", new Result(UNRESOLVED, .75), 1);
        assertEquals(.75, arrivals.limit());
        arrivals.add("near", new Result(ENTRY, .5, .49), arrivals.limit());
        assertEquals("near", arrivals.first().id());
        assertEquals(.375, arrivals.limit());
    }
}
