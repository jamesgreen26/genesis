package shipwrights.genesis.space.client;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3f;
import shipwrights.genesis.network.NavigationPacket;
import shipwrights.genesis.network.NavigationScene.Kind;
import shipwrights.genesis.network.NavigationScene.Pip;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.space.CelestialOrbitalSnapshot;
import shipwrights.genesis.space.OrbitingTransformProvider;
import shipwrights.genesis.space.Time;
import shipwrights.genesis.space.VantagePoint;
import shipwrights.genesis.space.client.components.StarGlowComponent;
import shipwrights.genesis.space.client.shading.CelestialShadowSet;
import shipwrights.genesis.space.orbit.NavigationView.Zoom;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

final class OrreryCelestials {
    private final MultiBufferSource.BufferSource buffers = MultiBufferSource.immediate(new BufferBuilder(16384));

    void draw(PoseStack pose, Registry<Celestial> registry, NavigationPacket frame, boolean visibility,
            Map<Pip, Double> hitRadii) {
        var eye = new Vector3d(pose.last().pose().origin(new Vector3f()));
        var time = CelestialOrbitalSnapshot.time(frame.sky());
        var visualizers = CelestialVisualizer.REGISTRY.registry();
        var bodies = frame.scene()
                             .pips()
                             .stream()
                             .filter(p -> p.kind() == Kind.BODY || p.kind() == Kind.STAR)
                             .sorted(Comparator.comparingDouble((Pip p) -> position(p).distanceSquared(eye)).reversed())
                             .limit(16)
                             .toList();
        var radii = new HashMap<Pip, Double>();
        double largest = 0;
        for (var pip : bodies) {
            var id = ResourceLocation.tryParse(pip.id());
            var body = id == null ? null : registry.get(id);
            if (body != null) largest = Math.max(largest, body.size());
        }
        for (var pip : bodies) {
            var id = ResourceLocation.tryParse(pip.id());
            var body = id == null ? null : registry.get(id);
            if (body == null || largest <= 0) continue;
            double radial = Math.sqrt(pip.x() * pip.x() + pip.y() * pip.y() + pip.z() * pip.z());
            double localSlope =
                    frame.scene().zoom() == Zoom.SYSTEM ? 32 / (Math.log(33) * Math.exp(radial * Math.log(33))) : 1;
            double geometric = .75 * body.size() * localSlope / frame.range();
            double symbol = Math.pow(body.size() / largest, .42);
            radii.put(
                    pip, Math.max(.012, Math.min(.225 * symbol, Math.max(.115 * symbol, .55 * Math.sqrt(geometric)))));
        }
        var fitted = new HashMap<>(radii);
        if (visibility) {
            double largestPlanet = 0;
            for (var pip : bodies) {
                var body = registry.get(ResourceLocation.parse(pip.id()));
                if (body != null && pip.kind() == Kind.BODY) largestPlanet = Math.max(largestPlanet, body.size());
            }
            for (var pip : bodies) {
                var body = registry.get(ResourceLocation.parse(pip.id()));
                if (body == null) continue;
                Celestial parent = body.transformProvider() instanceof OrbitingTransformProvider orbit
                        ? registry.get(orbit.parentId())
                        : null;
                fitted.put(pip,
                        visibilityRadius(pip.kind() == Kind.STAR, parent != null && !parent.castsLight(), body.size(),
                                largestPlanet, parent == null ? body.size() : parent.size()));
            }
        } else {
            for (var a : bodies)
                for (var other : bodies)
                    if (a != other && radii.containsKey(a) && radii.containsKey(other)) {
                        double sum = radii.get(a) + radii.get(other);
                        double gap = position(a).distance(position(other));
                        fitted.merge(a, radii.get(a) * Math.min(1, .48 * gap / sum), Math::min);
                    }
        }
        for (var pip : bodies) {
            var id = ResourceLocation.tryParse(pip.id());
            if (id == null) continue;
            var body = registry.get(id);
            var visualizer = visualizers.get(id);
            if (body == null || visualizer == null || !(body.size() > 0)) continue;
            hitRadii.put(pip, fitted.getOrDefault(pip, .012));
            drawBody(pose, registry, time, eye, pip, body, visualizer, frame.scene().zoom() == Zoom.SYSTEM,
                    fitted.getOrDefault(pip, .012));
        }
    }

    static double visibilityRadius(
            boolean star, boolean satellite, double size, double largestPlanet, double parentSize) {
        if (star) return .115;
        double ratio = Math.min(1, size / Math.max(1, satellite ? parentSize : largestPlanet));
        return satellite ? .042 + .020 * Math.sqrt(ratio) : .075 + .023 * Math.cbrt(ratio);
    }

    private void drawBody(PoseStack pose, Registry<Celestial> registry, Time time, Vector3d eye, Pip pip,
            Celestial body, CelestialVisualizer visualizer, boolean system, double radius) {
        double scale = 2 * radius / body.size();
        var centre = body.transformProvider().getPosition(registry, time);
        var virtualEye = eye.sub(position(pip), new Vector3d()).div(scale).add(centre);
        pose.pushPose();
        try {
            pose.translate(eye.x, eye.y, eye.z);
            pose.scale((float) scale, (float) scale, (float) scale);
            var context = new CelestialRenderContext(body, registry, VantagePoint.InSpace.INSTANCE, time, pose,
                    new Vec3(virtualEye.x, virtualEye.y, virtualEye.z), null, () -> CelestialShadowSet.NONE, buffers);
            int drawn = 0;
            for (var component : visualizer.components()) {
                if (component instanceof StarGlowComponent && !system) continue;
                if (++drawn > 8) break;
                component.render(context);
            }
        } finally {
            buffers.endBatch();
            pose.popPose();
        }
    }

    private static Vector3d position(Pip pip) {
        return new Vector3d(pip.x() * 1.5, pip.y() * .675, pip.z() * 1.5);
    }
}
