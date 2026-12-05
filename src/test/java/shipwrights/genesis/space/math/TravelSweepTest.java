package shipwrights.genesis.space.math;

import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.primitives.AABBd;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TravelSweepTest {
    @Test
    void cornerFlyThrough() {
        var result = TravelSweep.arrival(t -> OBB.createCube(2, new Quaterniond(), new Vector3d(430 - 93*t,337 + 93*t,0)),
                t -> OBB.createCube(768, new Quaterniond(), new Vector3d()), 93*Math.sqrt(2), 32, 512);
        assertEquals(TravelSweep.Status.ENTRY, result.status());
        assertEquals(13.0/93, result.time(), 1e-10);
    }

    @Test
    void rotationApexAndBudget() {
        var box = new AABBd(-12,-1,-1,12,1,1);
        var result = TravelSweep.departure(t -> new OBB(box, new Quaterniond().rotationZ(Math.PI*t), new Vector3d()), 13*Math.PI, 10, 512);
        assertEquals(TravelSweep.Status.ENTRY, result.status());
        assertTrue(result.time() < 0.5);
        assertEquals(TravelSweep.Status.UNRESOLVED, TravelSweep.departure(t -> new OBB(box, new Quaterniond().rotationZ(Math.PI*t), new Vector3d()), 13*Math.PI, 10, 0).status());
    }

    @Test
    void cornerOutsideRoundedShell() {
        var result = TravelSweep.arrival(t -> OBB.createCube(2, new Quaterniond(), new Vector3d(412,412,t)),
                t -> OBB.createCube(768, new Quaterniond(), new Vector3d()), 1, 32, 512);
        assertEquals(TravelSweep.Status.CLEAR, result.status());
    }
    @Test
    void rotatingPlanetSweepsStationaryHull() {
        var at = OBB.createCube(2, new Quaterniond(), new Vector3d(155,0,0));
        var result = TravelSweep.arrival(t -> at, t -> OBB.createCube(200, new Quaterniond().rotationZ(Math.PI*t/2),
                new Vector3d(t,0,0)), 1+Math.sqrt(3)*100*Math.PI/2, 32, 512);
        assertEquals(TravelSweep.Status.ENTRY, result.status());
        assertTrue(result.time() > 0 && result.time() < 0.5);
    }

    @Test
    void initiallyInsideAndStrictThreshold() {
        var cube = OBB.createCube(8, new Quaterniond(), new Vector3d());
        var boundary = OBB.createCube(2, new Quaterniond(), new Vector3d(37,0,0));
        assertEquals(TravelSweep.Status.CLEAR, TravelSweep.arrival(t -> boundary, t -> cube, 0, 32, 512).status());
        assertEquals(0, TravelSweep.arrival(t -> cube, t -> cube, 0, 32, 512).time());
    }
    @Test
    void earliestOfTwoRotatingCornerEntries() {
        double turn = Math.toRadians(151);
        var result = TravelSweep.arrival(t -> OBB.createCube(1,new Quaterniond().rotationZ(turn*t),new Vector3d(173,0,0)),
                t -> OBB.createCube(199,new Quaterniond().rotationZ(turn*t),new Vector3d()),turn*100*Math.sqrt(3),32,512);
        assertEquals(TravelSweep.Status.ENTRY,result.status());
        assertEquals(0.285,result.time(),0.002);
    }
}
