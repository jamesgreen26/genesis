package shipwrights.genesis.space.client.shading;

import net.minecraft.core.Registry;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniondc;
import org.joml.Vector3dc;
import org.joml.primitives.AABBd;
import org.joml.primitives.AABBdc;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.Daylight;
import shipwrights.genesis.space.Time;
import shipwrights.genesis.space.client.CelestialVisualizer;
import shipwrights.genesis.space.math.OBB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/// The shadows that fall on a celestial and everything drawn around it, worked out once for all of its components.
///
/// Every volume is in the celestial's local space. That's all they depend on of what they're cast on, besides its
/// centre, so components of any size around the celestial can share them.
///
/// @param others shadows cast by other celestials, nearest the celestial first, so that when there are more than a
///               shader can take, those most likely to reach it are kept
/// @param own    the shadow the celestial casts itself, for what's drawn around it, or null if it casts none
public record CelestialShadowSet(List<ShadowVolume> others, @Nullable ShadowVolume own) {
    public static final CelestialShadowSet NONE = new CelestialShadowSet(List.of(), null);

    /// The celestial's own shadow, if it has one, then the others'
    public List<ShadowVolume> withOwn() {
        if (own == null) return others;
        List<ShadowVolume> volumes = new ArrayList<>(others.size() + 1);
        volumes.add(own);
        volumes.addAll(others);
        return volumes;
    }

    /// The shadows that could fall on anything {@code components} draw around {@code celestial}
    public static CelestialShadowSet compute(Registry<Celestial> celestials, Celestial celestial, Time time,
                                             List<CelestialVisualizer.Component> components) {
        // Only as far out as what's drawn reaches
        AABBd bounds = null;
        for (CelestialVisualizer.Component component : components) {
            Optional<AABBdc> componentBounds = component.bounds(celestial);
            if (componentBounds.isEmpty()) continue;
            if (bounds == null) bounds = new AABBd(componentBounds.get());
            else bounds.union(componentBounds.get());
        }
        if (bounds == null) return NONE;

        Vector3dc position = celestial.transformProvider().getPosition(celestials, time);
        Quaterniondc rotation = celestial.transformProvider().getRotation(celestials, time);
        Optional<Vector3dc> light = Daylight.nearestLightSource(celestials, celestial, position, time);
        if (light.isEmpty()) return NONE;

        OBB self = new OBB(bounds, rotation, position);
        List<OBB> casters = CelestialShadows.casters(celestials, celestial, time).stream()
                .sorted(Comparator.comparingDouble(caster -> caster.center().distanceSquared(position)))
                .toList();
        List<ShadowVolume> others = ShadowVolume.compute(self, casters, light.get());
        // Never found among the others' shadows, which only looks for what's nearer the light than the celestial is
        ShadowVolume own = celestial.castsShadows()
                ? ShadowVolume.cast(self, CelestialShadows.cube(celestials, celestial, time), light.get())
                : null;
        return new CelestialShadowSet(others, own);
    }
}
