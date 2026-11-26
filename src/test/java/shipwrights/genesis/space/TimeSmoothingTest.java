package shipwrights.genesis.space;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimeSmoothingTest {

    private static final double EPSILON = 1e-9;

    @Test
    void startsWithNoOffset() {
        assertEquals(0, new TimeSmoothing().offset(1234), EPSILON);
    }

    @Test
    void takesAJumpBackOutAtOnce() {
        TimeSmoothing smoothing = new TimeSmoothing();
        smoothing.jumped(2, 1000);
        assertEquals(-2, smoothing.offset(1000), EPSILON);
    }

    @Test
    void fadesAJumpBackIn() {
        TimeSmoothing smoothing = new TimeSmoothing();
        smoothing.jumped(-1, 1000);
        double soon = smoothing.offset(1100);
        double later = smoothing.offset(1500);
        assertTrue(soon < 1 && soon > later && later > 0, soon + " then " + later);
        assertEquals(0, smoothing.offset(10_000), 1e-6);
    }

    @Test
    void addsJumpsToWhatsLeftOfTheLast() {
        TimeSmoothing smoothing = new TimeSmoothing();
        smoothing.jumped(1, 1000);
        double left = smoothing.offset(1200);
        smoothing.jumped(1, 1200);
        assertEquals(left - 1, smoothing.offset(1200), EPSILON);
    }

    @Test
    void showsLargeJumpsAtOnce() {
        TimeSmoothing smoothing = new TimeSmoothing();
        smoothing.jumped(1, 1000);
        smoothing.jumped(6000, 1000);
        assertEquals(0, smoothing.offset(1000), EPSILON);
    }
}
