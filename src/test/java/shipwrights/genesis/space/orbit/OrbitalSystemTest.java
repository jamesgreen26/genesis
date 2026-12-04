package shipwrights.genesis.space.orbit;

import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.orbit.ValidationReport.Code;
import shipwrights.genesis.space.orbit.ValidationReport.Warning;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.*;

class OrbitalSystemTest {
    private static final OptionalDouble AUTO = OptionalDouble.empty();

    @Test
    void activeFaceApproachPassesThroughCornerShell() {
        double radius = 384;
        double diagonal = Math.sqrt(3 * radius * radius);
        var full = OrbitalSystem.builder().root("planet", 1e6, diagonal + 1, OptionalDouble.of(8000))
                .withArrivalRadius("planet", diagonal + 32).build();
        var active = full.activeTravel(32);
        assertEquals(radius, active.body("planet").minimumRadius(), Math.ulp(radius));
        assertFalse(active.body("planet").arrivalRadius().isPresent());
        assertEquals(diagonal + 1, full.body("planet").minimumRadius());
        var motion = CelestialMotion.stationary(new Vector3d());
        var start = new StateVector(new Vector3d(420, 0, 0), new Vector3d(-20, 0, 0));
        var orbit = new ActiveOrbit("planet");
        var kick = orbit.stepPatched(start, active, motion, Epoch.at(0), 400, 0.05, 0.5);
        assertTrue(kick.x() < 0);
        assertTrue(orbit.globalReference().position().x() < 420);
        var star = OrbitalSystem.builder().root("star", 1e6, diagonal + 1, OptionalDouble.of(8000)).build();
        assertEquals(diagonal + 1, star.activeTravel(32).body("star").minimumRadius());
    }

    @Test
    void derivesGravityClearanceAndNestedRootReach() {
        OrbitalSystem system = OrbitalSystem.builder()
                .body("marker", "planet", 0, 1, 0, 40_000, 0.25, AUTO)
                .body("planet", "star", 2000, 1, 32, 100_000, 0.2, AUTO)
                .root("star", 20_000, 0.5, 8, AUTO).build();
        OrbitalSystem.Body planet = system.body("planet");
        assertEquals(500_000_000, system.body("star").mu());
        assertEquals(10_000_000, planet.mu());
        double clearance = Math.sqrt(3_000_000) + 32;
        assertEquals(clearance, planet.minimumRadius(), 4 * Math.ulp(clearance));
        double soi = 100_000 / Math.pow(50, 0.4);
        assertEquals(soi, planet.soi(), 4 * Math.ulp(soi));
        assertEquals(Optional.of("star"), planet.parent());
        assertEquals(340_000, system.body("star").soi());
        assertEquals(2, system.body("marker").depth());
        assertFalse(system.body("marker").isPrimary());
        assertTrue(system.validationReport().warnings().isEmpty());
    }

    @Test
    void rootExtentIncludesDescendantSoiAndUsesOnlyItsOwnTree() {
        OrbitalSystem system = OrbitalSystem.builder().root("star", 5e8, 1000)
                .body("planet", "star", 1e7, 600, 100_000, 0.25, OptionalDouble.of(20_000))
                .root("other", 5e8, 900).body("outpost", "other", 1e5, 100, 200_000, 0, OptionalDouble.of(1500)).build();
        assertEquals(290_000, system.body("star").soi());
        assertEquals(403_000, system.body("other").soi());
    }

    @Test
    void capsBothDerivedAndExplicitValuesAndPreservesAuthoredRadius() {
        OrbitalSystem system = OrbitalSystem.builder().root("root", 1e8, 250, OptionalDouble.of(10_000))
                .body("estimated", "root", 1e8, 250, 20_000, 0, AUTO)
                .body("explicit", "root", 1e7, 250, 20_000, 0, OptionalDouble.of(12_000)).build();
        assertEquals(Math.nextDown(10_000.0), system.body("estimated").soi());
        assertEquals(Math.nextDown(10_000.0), system.body("explicit").soi());
        assertEquals(OptionalDouble.of(12_000), system.body("explicit").authoredSoi());
        assertEquals(AUTO, system.body("estimated").authoredSoi());
        assertWarning(system, Code.SOI_EXCEEDS_PARENT, "estimated", "root");
        assertWarning(system, Code.SOI_EXCEEDS_PARENT, "explicit", "root");
        assertWarning(system, Code.POSSIBLE_SIBLING_OVERLAP, "explicit", "estimated");
    }

    @Test
    void moonCannotLeakPastPlanetEvenWhenInsideItsCappedRadius() {
        OrbitalSystem system = OrbitalSystem.builder().root("star", 1e9, 1000, OptionalDouble.of(1e6))
                .body("planet", "star", 1e7, 10_000, 300).body("moon", "planet", 1e5, 20_000, 100).build();
        Map<String, Double> centers = Map.of("moon", 101_000.0, "planet", 100_000.0);
        assertEquals(Math.nextDown(10_000.0), system.body("moon").soi());
        assertEquals(Optional.of("star"), at(system, 115_000, 0, null, centers));
        assertEquals(Optional.of("star"), at(system, 110_500, 0, "moon", centers));
        assertEquals(Optional.of("moon"), at(system, 110_005, 0, "moon", centers));
        assertEquals(Optional.of("star"), at(system, 110_005, 0, "star", centers));
    }

    @Test
    void handoffInRootShellRetainsAncestorBandWithoutEnlargingOtherGates() {
        OrbitalSystem system = OrbitalSystem.builder().root("star", 1e9, 1000, OptionalDouble.of(1e6))
                .body("planet", "star", 1e7, 10_000, 300).body("moon", "planet", 1e5, 1000, 100).build();
        Map<String, Double> centers = Map.of("planet", 999_000.0, "moon", 1_000_000.0);
        assertEquals(Optional.empty(), at(system, 1_000_500, 0, null, centers));
        Optional<String> selected = at(system, 1_000_500, 0, "star", centers);
        assertEquals(Optional.of("moon"), selected);
        assertEquals(selected, at(system, 1_000_500, 0, selected.orElseThrow(), centers));
        assertEquals(Optional.empty(), at(system, 1_001_001, 0, "moon", centers));
    }

    @Test
    void validatesOptionalArrivalRadiusIndependentlyOfGravityAndSnapshotLifetime() {
        OrbitalSystem.Builder builder = OrbitalSystem.builder().withArrivalRadius("planet", 1250)
                .root("star", 1e9, 1000, OptionalDouble.of(1e6)).body("planet", "star", 1e7, 10_000, 300);
        OrbitalSystem first = builder.build();
        assertEquals(OptionalDouble.of(1250), first.body("planet").arrivalRadius());
        assertEquals(AUTO, first.body("star").arrivalRadius());
        for (double invalid : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            OrbitalSystem second = builder.withArrivalRadius("planet", invalid).build();
            assertWarning(second, Code.INVALID_ARRIVAL_RADIUS, "planet", null);
            assertTrue(second.body("planet").isPrimary());
            assertEquals(AUTO, second.body("planet").arrivalRadius());
        }
        assertEquals(OptionalDouble.of(1250), first.body("planet").arrivalRadius());
    }

    @Test
    void unknownParentIsNotAnImplicitRoot() {
        OrbitalSystem system = OrbitalSystem.builder().root("star", 1e9, 1000, OptionalDouble.of(100_000))
                .independent("unknown", 1e7, 900, AUTO)
                .independent("custom", 1e7, 900, OptionalDouble.of(4000))
                .body("child", "unknown", 1e5, 100, 15_000, 0, AUTO).build();
        assertWarning(system, Code.NO_HIERARCHY_OR_SOI, "unknown", null);
        assertFalse(system.body("unknown").isPrimary());
        assertFalse(system.body("child").isPrimary());
        assertTrue(system.body("custom").isPrimary());
        assertEquals(Optional.of("custom"), at(system, 40_000, 0, null, Map.of("custom", 40_000.0)));
        assertEquals(Optional.empty(), at(system, 200_000, 0, "custom", Map.of("custom", 200_000.0)));
    }

    @Test
    void customProviderNeedsCommonContainingRootOrExplicitOwner() {
        OrbitalSystem system = OrbitalSystem.builder().root("a", 1e9, 1000, OptionalDouble.of(100_000))
                .root("b", 1e9, 1000, OptionalDouble.of(100_000))
                .independent("unknown", 1e6, 100, OptionalDouble.of(5000))
                .independent("owned", "a", 1e7, 5000, 200).build();
        Map<String, Double> centers = Map.of("b", 400_000.0, "unknown", 501_000.0, "owned", 498_000.0);
        assertEquals(Optional.of("b"), at(system, 498_000, 0, null, centers));
    }

    @Test
    void radiallySeparatedSiblingSpheresDoNotGenerateOverlapWarnings() {
        OrbitalSystem system = OrbitalSystem.builder().root("star", 1e9, 2000, OptionalDouble.of(400_000))
                .body("inner", "star", 1e7, 200, 80_000, 0.1, OptionalDouble.of(5000))
                .body("outer", "star", 1e6, 200, 120_000, 0.05, OptionalDouble.of(2000)).build();
        assertTrue(system.validationReport().warnings().isEmpty());
    }

    @Test
    void selectsDeepestThenSmallestThenIdRegardlessOfInsertionOrPriorSibling() {
        OrbitalSystem.Builder builder = OrbitalSystem.builder().add("star", Optional.empty(), 1e9, 500_000, 1000)
                .add("beta", Optional.of("star"), 1e7, 5000, 350)
                .add("alpha", Optional.of("star"), 1e7, 5000, 350)
                .add("wide", Optional.of("star"), 1e7, 6000, 400);
        OrbitalSystem first = builder.build();
        assertEquals(Optional.of("alpha"), at(first, 0, 0, "beta", Map.of()));
        OrbitalSystem second = builder.add("moon", Optional.of("wide"), 1e5, 5500, 150).build();
        assertEquals(Optional.of("moon"), at(second, 0, 0, "alpha", Map.of()));
        assertNull(first.body("moon"));
        assertThrows(UnsupportedOperationException.class, () -> first.bodies().clear());
    }

    @Test
    void appliesClosedEntryAndExitBoundariesAtQueriedEpoch() {
        OrbitalSystem system = OrbitalSystem.builder().add("star", Optional.empty(), 1e9, 200_000, 1500)
                .add("planet", Optional.of("star"), 1e7, 10_000, 800).build();
        Map<String, Double> centers = Map.of("planet", 80_000.0);
        assertEquals(Optional.of("planet"), at(system, 90_200, 10, null, centers));
        assertEquals(Optional.of("star"), at(system, Math.nextUp(90_200.0), 10, null, centers));
        double exit = 80_200 + (10_000 * OrbitalSystem.EXIT_FACTOR + 1e-8);
        assertEquals(Optional.of("planet"), at(system, Math.nextDown(exit), 10, "planet", centers));
        assertEquals(Optional.of("star"), at(system, Math.nextUp(exit), 10, "planet", centers));
        assertEquals(Optional.empty(), at(system, 200_201, 10, null, centers));
        assertEquals(Optional.of("star"), at(system, 200_201, 10, "star", centers));
    }

    @Test
    void onlyExplicitRootInfinityMakesAnUnboundedPrimary() {
        OrbitalSystem system = OrbitalSystem.builder().root("unbounded", 1e9, 2000, OptionalDouble.of(Double.POSITIVE_INFINITY))
                .root("empty", 1e9, 2000).body("bad", "unbounded", 1e6, Double.POSITIVE_INFINITY, 200).build();
        assertWarning(system, Code.INVALID_SOI, "bad", null);
        assertWarning(system, Code.INVALID_SOI, "empty", null);
        assertFalse(system.body("bad").isPrimary());
        assertFalse(system.body("empty").isPrimary());
        assertEquals(Double.POSITIVE_INFINITY, system.body("unbounded").soi());
        assertEquals(Optional.of("unbounded"), at(system, 1e12, 0, null, Map.of()));
    }

    @Test
    void unrelatedRootDoesNotEnableExteriorChild() {
        OrbitalSystem system = OrbitalSystem.builder().add("a", Optional.empty(), 1e9, 200_000, 1500)
                .add("b", Optional.empty(), 1e9, 200_000, 1500)
                .add("moon", Optional.of("a"), 1e6, 8000, 300).build();
        assertEquals(Optional.of("b"), at(system, 800_000, 0, "moon", Map.of("moon", 800_000.0, "b", 800_000.0)));
    }

    @Test
    void warnsOnInvalidPathsAndParametersWithoutLosingValidBodies() {
        OrbitalSystem system = OrbitalSystem.builder().root("star", 1e9, 1000, OptionalDouble.of(500_000))
                .body("orphan", "absent", 1e6, 2000, 200).body("a", "b", 1e6, 2000, 200)
                .body("b", "a", 1e6, 2000, 200).body("descendant", "b", 1e6, 2000, 200)
                .body("bad", "star", Double.NaN, Double.NaN, 12_000, Double.NaN, OptionalDouble.of(Double.POSITIVE_INFINITY))
                .body("small", "star", 1e5, 120, 150).body("small", "star", 1e9, 2000, 250).build();
        assertWarning(system, Code.MISSING_PARENT, "orphan", "absent");
        assertWarning(system, Code.CYCLE, "a", "b");
        assertWarning(system, Code.CYCLE, "b", "a");
        for (String id : new String[]{"orphan", "a", "b", "descendant"}) assertNull(system.body(id));
        assertFalse(system.body("bad").isPrimary());
        for (Code code : new Code[]{Code.INVALID_MU, Code.INVALID_MINIMUM_RADIUS, Code.INVALID_SOI, Code.INVALID_ORBIT}) {
            assertWarning(system, code, "bad", null);
        }
        assertWarning(system, Code.SOI_BELOW_MINIMUM_RADIUS, "small", null);
        assertWarning(system, Code.DUPLICATE_ID, "small", null);
        assertEquals(120, system.body("small").soi());
        assertTrue(system.body("star").isPrimary());
    }

    private static void assertWarning(OrbitalSystem system, Code code, String id, String related) {
        Warning expected = new Warning(code, id, Optional.ofNullable(related));
        assertTrue(system.validationReport().warnings().contains(expected), expected::toString);
    }

    private static Optional<String> at(OrbitalSystem system, double x, double t, String previous, Map<String, Double> centers) {
        CelestialMotion motion = new CelestialMotion() {
            @Override
            public Vector3dc position(String id, Epoch time) {
                return new Vector3d(centers.getOrDefault(id, 0.0) + 20 * time.since(Epoch.at(0)), 0, 0);
            }

            @Override
            public Vector3dc velocity(String id, Epoch time) {
                return new Vector3d(20, 0, 0);
            }

            @Override
            public double relativeSpeedBound(String id, Optional<String> primary, Epoch t0, Epoch t1) {
                return primary.isPresent() ? 0 : 20;
            }

            @Override
            public double relativeAccelerationBound(String id, Optional<String> primary, Epoch t0, Epoch t1) {
                return 0;
            }
        };
        return system.primaryAt(new Vector3d(x, 0, 0), t, motion, Optional.ofNullable(previous));
    }
}
