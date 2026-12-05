package shipwrights.genesis.compat.vs;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.orbit.ActiveOrbit;
import shipwrights.genesis.space.orbit.SurfaceVelocity.Plane;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TravelSafetyTest {
    @Test
    void nativePivotChangeWithinUnchangedBoundsRequiresNewPublication() {
        var p = new Vector3d(-28040000,128.5,12290000);
        var h = new TravelHistory.Hull(1,Set.of(1L),p.sub(2,2,2,new Vector3d()),p.add(2,2,2,new Vector3d()),new Vector3d(1),p);
        assertTrue(h.certifies(p.add(1.19e-8,0,0,new Vector3d())));
        assertFalse(h.certifies(p.add(0.125,0,0,new Vector3d())));
        assertFalse(h.sameGeometry(new TravelHistory.Hull(1,h.group(),h.min(),h.max(),h.scale(),p.add(0.125,0,0,new Vector3d()))));
    }

    @Test
    void lateBrakeDoesNotRebound() {
        var n = new Vector3d(1,0,0);
        var v = new Vector3d(-200,0,0);
        double minimum = ShipOrbitGravity.holdLimit(0.01,-200,1.0/60,4);
        var after = v.add(new ActiveOrbit(null).constrainOnly(v,List.of(new Plane(n,minimum),new Plane(new Vector3d(-1,0,0),-2)),400),new Vector3d());
        assertTrue(after.x >= 0 && after.x <= 2);
        assertEquals(0,after.x);
        assertEquals(2,ShipOrbitGravity.holdLimit(-0.1,0,1.0/60,4));
    }

    @Test
    void exactClearanceCanRelease() {
        assertTrue(ShipOrbitGravity.releasable(0,true,false,false));
        assertFalse(ShipOrbitGravity.releasable(-Double.MIN_VALUE,true,false,false));
        assertFalse(ShipOrbitGravity.releasable(0,true,true,false));
        assertFalse(ShipOrbitGravity.releasable(0,false,false,false));
    }
}
