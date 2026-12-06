package shipwrights.genesis.space.client;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OrreryRibbonTest {
    @Test
    void squareOuterStationAndSharedInnerMiter() {
        List<List<Vector3d>> quads = new ArrayList<>();
        var ribbon = new OrreryRibbon(new Vector3d(0, 0, 5), .05, (a, b, c, d) -> quads.add(
                List.of(new Vector3d(a), new Vector3d(b), new Vector3d(c), new Vector3d(d))));
        ribbon.add(new Vector3d(), new Vector3d(1, 0, 0));
        ribbon.add(new Vector3d(1, 0, 0), new Vector3d(1, 1, 0));
        ribbon.end();
        assertEquals(3, quads.size());
        var joint = quads.get(0);
        assertTrue(joint.get(0).equals(joint.get(3)) ^ joint.get(1).equals(joint.get(2)));
        assertTrue(quads.stream().flatMap(List::stream).allMatch(Vector3d::isFinite));
    }

    @Test
    void loopsJoinOnceAndDisjointSegmentsDoNotJoin() {
        var a = new Vector3d(); var b = new Vector3d(1, 0, 0); var c = new Vector3d(0, 1, 0);
        int[] count = {0};
        var ribbon = new OrreryRibbon(new Vector3d(3,0,0), .04, (x,y,z,w) -> {
            count[0]++;
            assertTrue(x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite());
        });
        ribbon.add(a,b); ribbon.add(b,c); ribbon.add(c,a); ribbon.close();
        assertEquals(6,count[0]);
        count[0]=0;
        ribbon.add(a,b); ribbon.add(c,a); ribbon.end();
        assertEquals(2,count[0]);
    }

    @Test
    void croppedStripKeepsPerStationAlphaAcrossItsBevel() {
        var alphas = new ArrayList<List<Double>>();
        var strip = new OrreryRibbon(new Vector3d(0, 0, 4), .02,
                (a, b, c, d, lo, hi) -> alphas.add(List.of(lo, hi)));
        strip.add(new Vector3d(), new Vector3d(1, 0, 0), 1, .5);
        strip.add(new Vector3d(1, 0, 0), new Vector3d(1, 1, 0), .5, 0);
        strip.end();
        assertEquals(List.of(List.of(.5, .5), List.of(1d, .5), List.of(.5, 0d)), alphas);
    }

    @Test
    void rimClipsAcrossAndRejectsOutside() {
        var chord = OrreryRibbon.clip(new Vector3d(-3,0,0), new Vector3d(3,0,0),1.44);
        assertNotNull(chord); assertTrue(chord.exit());
        assertEquals(-1.44,chord.a().x,1e-12); assertEquals(1.44,chord.b().x,1e-12);
        assertNull(OrreryRibbon.clip(new Vector3d(2,0,0),new Vector3d(2,1,0),1.44));
    }
}
