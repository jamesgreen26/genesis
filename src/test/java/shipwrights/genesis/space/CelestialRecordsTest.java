package shipwrights.genesis.space;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CelestialRecordsTest {

    private static final ResourceLocation MOON = ResourceLocation.fromNamespaceAndPath("genesis", "moon");
    private static final ResourceLocation SUN = ResourceLocation.fromNamespaceAndPath("genesis", "sun");

    @Test
    void pageIsTaggedIdAndHash() {
        String page = CelestialRecords.page(MOON);
        assertTrue(page.matches("<celestial>genesis:moon#[0-9a-f]{8}</celestial>"), page);
    }

    @Test
    void readsBackWhatItWrites() {
        assertEquals(MOON, CelestialRecords.read(CelestialRecords.contents(MOON)));
        assertEquals(SUN, CelestialRecords.read(CelestialRecords.contents(SUN)));
    }

    @Test
    void hashIsTheSameEveryTime() {
        assertEquals(CelestialRecords.contents(MOON), CelestialRecords.contents(MOON));
    }

    @Test
    void rejectsWhatWasWrittenByHand() {
        // Another celestial's hash
        String sunHash = CelestialRecords.contents(SUN).substring("genesis:sun".length());
        assertNull(CelestialRecords.read("genesis:moon" + sunHash));
        assertNull(CelestialRecords.read("genesis:moon"));
        assertNull(CelestialRecords.read("genesis:moon#"));
        assertNull(CelestialRecords.read("genesis:moon#00000000"));
        assertNull(CelestialRecords.read("Not An Id#00000000"));
    }
}
