package shipwrights.genesis.space.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OrreryVisibilityTest {
    @Test
    void shippedSystemKeepsReadableGradesAtAllSeparations() {
        double sun = OrreryCelestials.visibilityRadius(true, false, 9600, 768, 9600);
        double planet = OrreryCelestials.visibilityRadius(false, false, 768, 768, 9600);
        double moon = OrreryCelestials.visibilityRadius(false, true, 232, 768, 768);
        assertEquals(.115, sun);
        assertEquals(.098, planet);
        assertTrue(moon >= .042 && moon < planet && planet < sun);
        assertEquals(.075, OrreryCelestials.visibilityRadius(false, false, 0, 768, 9600));
    }
}
