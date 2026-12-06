package shipwrights.genesis.space.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import net.minecraft.world.phys.BlockHitResult;
import shipwrights.genesis.network.NavigationPacket;
import shipwrights.genesis.space.orbit.EventFinder;
import shipwrights.genesis.network.NavigationScene.Kind;
import shipwrights.genesis.space.orbit.NavigationView.Zoom;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import shipwrights.genesis.network.NavigationScene.Pip;
import shipwrights.genesis.network.NavigationScene.Trace;
import shipwrights.genesis.space.orbit.NavigationForecast;
import shipwrights.genesis.GenesisMod;
import shipwrights.genesis.space.OrbitalMode;
import shipwrights.genesis.space.Celestial;
import shipwrights.genesis.content.navigation.NavigationProjector;
import shipwrights.genesis.space.orbit.NavigationForecast.Point;

@Mod.EventBusSubscriber(modid = GenesisMod.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class NavigationProjectorRenderer implements BlockEntityRenderer<NavigationProjector> {
    private final OrreryCelestials celestials = new OrreryCelestials();

    public NavigationProjectorRenderer(BlockEntityRendererProvider.Context context) {}

    @SubscribeEvent
    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(NavigationProjector.TYPE.get(), NavigationProjectorRenderer::new);
    }

    @Override
    public void render(
            NavigationProjector p, float partial, PoseStack stack, MultiBufferSource buffers, int light, int overlay) {
        var packet = p.frame;
        if (p.getLevel() == null || !GenesisMod.isSpaceDimension(p.getLevel())
                || !OrbitalMode.enabled(p.getLevel().registryAccess().registryOrThrow(Celestial.REGISTRY_KEY)))
            return;
        boolean unavailable =
                packet == null || packet.path().points().isEmpty() || p.getLevel().getGameTime() - p.received > 40;
        double diameter = packet == null ? 3 : packet.scene().diameter();
        stack.pushPose();
        stack.translate(.5, 1.16 + .23 * diameter, .5);
        double distance = stack.last().pose().getTranslation(new Vector3f()).length();
        if (distance > 24) {
            stack.popPose();
            return;
        }
        boolean near = distance < 10;
        stack.scale((float) (diameter / 3), (float) (diameter / 3), (float) (diameter / 3));
        var hitRadii = new HashMap<Pip, Double>();
        if (near && !unavailable)
            celestials.draw(stack, p.getLevel().registryAccess().registryOrThrow(Celestial.REGISTRY_KEY), packet,
                    p.visibilitySize, hitRadii);
        OrreryGeometry.survey(stack, buffers.getBuffer(OrreryGeometry.LIGHT), near && !unavailable);
        if (unavailable) {
            stack.popPose();
            return;
        }
        var scene = packet.scene();
        var mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.getMainCamera();
        double wall = mc.hitResult == null ? Double.POSITIVE_INFINITY
                                           : mc.hitResult.getLocation().distanceTo(camera.getPosition());
        int hover = near ? hover(stack, scene.pips(), hitRadii, wall, diameter / 3) : -1;
        if (near) drawTracks(stack, buffers, scene.traces(), hover);
        var lines = buffers.getBuffer(OrreryGeometry.LINES);
        for (var pip : scene.pips()) {
            var v = new Vector3d(pip.x(), pip.y(), pip.z()).mul(1.5);
            boolean vessel = pip.kind() == Kind.SHIP || pip.kind() == Kind.COAST;
            if (near) stem(stack, lines, v, 0x498aa2);
            if (!vessel && !near) chevron(stack, lines, v, 0x72c6e6, .025);
        }
        var ribbon = buffers.getBuffer(OrreryGeometry.LIGHT);
        var points = packet.path().points();
        var ship = map(points.get(0), packet.range());
        var old = p.previous;
        if (old != null && old.scene().zoom() == scene.zoom() && old.scene().elapsed() <= scene.elapsed()
                && old.ship() == packet.ship() && old.primary().equals(packet.primary())
                && old.range() == packet.range() && !old.path().points().isEmpty() && packet.cycling() == old.cycling()
                && Math.abs(packet.sky().since(old.sky()) - (packet.cycling() ? (packet.tick() - old.tick()) / 20d : 0))
                        <= .15) {
            double t = Math.min(
                    1, (p.getLevel().getGameTime() - p.received + partial) / Math.max(1, packet.tick() - old.tick()));
            if (scene.zoom() != Zoom.LOCAL) ship = map(old.path().points().get(0), old.range()).lerp(ship, t);
        }
        Vector3d beaconPosition = ship;
        double width = .011;
        if (scene.zoom() == Zoom.SYSTEM) {
            var eye = new Vector3d(stack.last().pose().origin(new Vector3f()));
            for (var pip : scene.pips()) {
                if (pip.kind() != Kind.BODY && pip.kind() != Kind.STAR) continue;
                var centre = new Vector3d(pip.x(), pip.y(), pip.z()).mul(1.5);
                var delta = ship.sub(centre, new Vector3d()).mul(1, .45, 1);
                var sight = centre.mul(1, .45, 1, new Vector3d()).sub(eye).normalize();
                double alongSight = delta.dot(sight);
                if (alongSight > 0) continue;
                delta.fma(-alongSight, sight);
                if (delta.lengthSquared() < .085 * .085) {
                    if (delta.lengthSquared() < 1e-10) {
                        delta.set(0, 1, 0).fma(-sight.y, sight);
                        if (delta.lengthSquared() < 1e-10) delta.set(1, 0, 0);
                    }
                    beaconPosition = delta.normalize(.115).mul(1, 1 / .45, 1).add(ship);
                    width = .004;
                    break;
                }
            }
        }
        if (ship.length() <= 1.5) {
            if (beaconPosition != ship) {
                var leader = OrreryGeometry.ribbon(stack, ribbon, .003, OrreryGeometry.VESSEL, 130);
                leader.add(ship, beaconPosition);
                leader.end();
            }
        }
        var core = OrreryGeometry.ribbon(stack, ribbon, width, OrreryGeometry.VESSEL, 242);
        var halo = OrreryGeometry.ribbon(stack, ribbon, width * .027 / .011, 0x18b8ff, 65);
        Vector3d last = null, exit = null, exitDirection = null, endPoint = null, endDirection = null;
        int markerIndex = 0, leg = 0;
        for (int pointIndex = 0; pointIndex < points.size(); pointIndex++) {
            while (markerIndex < packet.path().markers().size()
                    && packet.path().markers().get(markerIndex).point() < pointIndex) {
                var kind = packet.path().markers().get(markerIndex++).kind();
                if (kind == EventFinder.Kind.ENTRY || kind == EventFinder.Kind.EXIT) {
                    leg++;
                    core.end();
                    halo.end();
                    core = OrreryGeometry.ribbon(stack, ribbon, width * .85, leg % 2 == 1 ? 0x83adee : 0x82cfb6, 166);
                    halo = OrreryGeometry.ribbon(stack, ribbon, width * 1.65, 0x527cae, 43);
                }
            }
            var point = points.get(pointIndex);
            var v = map(point, packet.range());
            if (last != null) {
                var clip = OrreryRibbon.clip(last, v, 1.44);
                if (clip != null) {
                    double fade = packet.path().truncated() ? Math.min(1, (points.size() - pointIndex - 1) / 4d) : 1;
                    double before = packet.path().truncated() ? Math.min(1, (points.size() - pointIndex) / 4d) : 1;
                    core.add(clip.a(), clip.b(), before, fade);
                    halo.add(clip.a(), clip.b(), before, fade);
                    endPoint = clip.b();
                    endDirection = clip.b().sub(clip.a(), new Vector3d());
                    if (clip.exit() && exit == null) {
                        exit = endPoint;
                        exitDirection = endDirection;
                    }
                    if (clip.exit()) {
                        core.end();
                        halo.end();
                    }
                } else {
                    core.end();
                    halo.end();
                }
            }
            last = v;
        }
        if (packet.path().end() == NavigationForecast.End.PERIOD && exit == null) {
            core.close();
            halo.close();
        } else {
            core.end();
            halo.end();
            if (endPoint != null
                    && (exit != null
                            || !packet.path().truncated() && packet.path().end() != NavigationForecast.End.CONTACT))
                arrowhead(
                        stack, core, halo, exit != null ? exit : endPoint, exit != null ? exitDirection : endDirection);
        }
        var preview = OrreryGeometry.ribbon(stack, ribbon, width * .7, 0xb590f5, 155);
        Vector3d prior = null;
        for (var q : packet.path().previews()) {
            var v = new Vector3d(q.x(), q.y(), q.z()).mul(1.5 / 32767);
            if (q.start())
                preview.end();
            else if (prior != null) {
                var clip = OrreryRibbon.clip(prior, v, 1.44);
                if (clip != null)
                    preview.add(
                            clip.a(), clip.b(), 1, packet.path().truncated() && q.point() == points.size() - 1 ? 0 : 1);
            }
            prior = v;
        }
        preview.end();
        for (var pip : scene.pips()) {
            if (pip.kind() == Kind.SHIP || pip.kind() == Kind.COAST)
                OrreryGeometry.beacon(stack, buffers, new Vector3d(pip.x(), pip.y(), pip.z()).mul(1.5), .019,
                        pip.kind() == Kind.COAST ? 0xa69cba : 0xb5c4c9, false);
        }
        if (ship.length() <= 1.5)
            OrreryGeometry.beacon(stack, buffers, beaconPosition, beaconPosition == ship ? .039 : .024, 0xffa74b, true);
        lines = buffers.getBuffer(OrreryGeometry.LINES);
        if (ship.length() <= 1.5) {
            stem(stack, lines, ship, 0x71c7d7);
        }
        if (hover >= 0) {
            var pip = scene.pips().get(hover);
            var v = new Vector3d(pip.x(), pip.y(), pip.z()).mul(1.5);
            String name = pip.id().startsWith("#") ? "Ship " + pip.id() : pip.id().substring(pip.id().indexOf(':') + 1);
            tag(stack, buffers, v, hitRadii.getOrDefault(pip, .03) + .06, .008f, name, 0xffdfc8ff);
        }
        stack.popPose();
    }

    private static int hover(PoseStack pose, List<Pip> pips, Map<Pip, Double> sizes, double nearest, double scale) {
        int hit = -1;
        for (int i = 0; i < pips.size(); i++) {
            var p = pips.get(i);
            double radius = sizes.getOrDefault(p, p.kind() == Kind.COAST || p.kind() == Kind.SHIP ? .028 : 0d) * scale;
            if (radius <= 0) continue;
            var q = pose.last().pose().transformPosition(p.x() * 1.5f, p.y() * .675f, p.z() * 1.5f, new Vector3f());
            double disc = radius * radius - q.x * q.x - q.y * q.y;
            if (disc >= 0) {
                double d = -q.z - Math.sqrt(disc);
                if (d >= 0 && d < nearest) {
                    nearest = d;
                    hit = i;
                }
            }
        }
        return hit;
    }

    private static void drawTracks(PoseStack pose, MultiBufferSource buffers, List<Trace> points, int hover) {
        var out = buffers.getBuffer(OrreryGeometry.LIGHT);
        trackPass(pose, out, points, hover, false);
        if (hover >= 0) trackPass(pose, out, points, hover, true);
    }

    private static void trackPass(
            PoseStack pose, VertexConsumer out, List<Trace> points, int hover, boolean highlighted) {
        for (int first = 0; first < points.size();) {
            int end = first + 1;
            while (end < points.size() && !points.get(end).start() && points.get(end).pip() == points.get(first).pip())
                end++;
            int n = end - first;
            boolean selected = hover >= 0 && points.get(first).pip() == hover;
            if (n >= 2 && selected == highlighted) {
                Vector3d[] v = new Vector3d[n];
                double[] length = new double[n];
                for (int j = 0; j < n; j++) {
                    var p = points.get(first + j);
                    v[j] = new Vector3d(p.x(), p.y(), p.z()).mul(1.5 / 32767);
                    if (j > 0) length[j] = length[j - 1] + v[j - 1].distance(v[j]);
                }
                boolean loop = n > 2 && v[0].distanceSquared(v[n - 1]) < 1e-10;
                var track = OrreryGeometry.ribbon(
                        pose, out, selected ? .018 : .006, selected ? 0xda65ff : 0xb8a6bd, selected ? 248 : 162);
                var glow = selected ? OrreryGeometry.ribbon(pose, out, .032, 0x9f32ff, 105) : null;
                double feather = Math.min(.20, length[n - 1] * .45);
                for (int j = 1; j < n; j++) {
                    double a = fade(length[j - 1], length[n - 1], feather, loop),
                           b = fade(length[j], length[n - 1], feather, loop);
                    if (!loop && n == 2) {
                        var mid = v[0].lerp(v[1], .5, new Vector3d());
                        track.add(v[0], mid, a, 1);
                        track.add(mid, v[1], 1, b);
                        if (glow != null) {
                            glow.add(v[0], mid, a, 1);
                            glow.add(mid, v[1], 1, b);
                        }
                    } else {
                        track.add(v[j - 1], v[j], a, b);
                        if (glow != null) glow.add(v[j - 1], v[j], a, b);
                    }
                }
                if (loop) {
                    track.close();
                    if (glow != null) glow.close();
                } else {
                    track.end();
                    if (glow != null) glow.end();
                }
            }
            first = end;
        }
    }

    private static double fade(double at, double length, double feather, boolean loop) {
        if (loop || feather <= 0) return 1;
        double t = Math.min(1, Math.min(at, length - at) / feather);
        return t * t * (3 - 2 * t);
    }
    private static void tag(
            PoseStack stack, MultiBufferSource buffers, Vector3d v, double lift, float size, String label, int colour) {
        stack.pushPose();
        stack.translate(v.x, v.y * .45 + lift, v.z);
        stack.mulPose(stack.last().pose().getNormalizedRotation(new Quaternionf()).invert());
        stack.scale(size, -size, -size);
        caption(stack, buffers, label, 0, colour);
        stack.popPose();
    }
    private static void stem(PoseStack s, VertexConsumer lines, Vector3d v, int c) {
        var base = new Vector3d(v.x, OrreryGeometry.DATUM / .45, v.z);
        if (v.distanceSquared(base) > 1e-8) line(s, lines, base, v, c);
        for (int i = 0; i < 8; i++) line(s, lines, radial(base, .032, i), radial(base, .032, i + 1), c);
    }
    private static Vector3d radial(Vector3d v, double r, int i) {
        return new Vector3d(v).add(r * Math.cos(i * Math.PI / 4), 0, r * Math.sin(i * Math.PI / 4));
    }
    private static void arrowhead(
            PoseStack pose, OrreryRibbon core, OrreryRibbon halo, Vector3d tip, Vector3d direction) {
        var axis = direction.mul(1, .45, 1, new Vector3d());
        if (axis.lengthSquared() < 1e-12) return;
        axis.normalize();
        var point = tip.mul(1, .45, 1, new Vector3d());
        var eye = new Vector3d(pose.last().pose().origin(new Vector3f()));
        var side = axis.cross(point.sub(eye, new Vector3d()), new Vector3d());
        if (side.lengthSquared() < 1e-12) axis.cross(0, 1, 0, side);
        if (side.lengthSquared() < 1e-12) axis.cross(1, 0, 0, side);
        side.normalize(.044);
        var base = point.fma(-.095, axis);
        var left = base.add(side, new Vector3d()).mul(1, 1 / .45, 1);
        var right = base.sub(side, new Vector3d()).mul(1, 1 / .45, 1);
        for (var layer : List.of(halo, core)) {
            layer.add(left, tip);
            layer.add(tip, right);
            layer.end();
        }
    }
    private static void caption(PoseStack stack, MultiBufferSource buffers, String label, int y, int color) {
        var font = Minecraft.getInstance().font;
        String text = font.plainSubstrByWidth(label, 265);
        font.drawInBatch(text, -font.width(text) / 2f, y, color, false, stack.last().pose(), buffers,
                Font.DisplayMode.NORMAL, 0x60203240, LightTexture.FULL_BRIGHT);
    }

    private static Vector3d map(Point p, double range) {
        return new Vector3d(p.x() / range, p.y() / range, p.z() / range).mul(1.5);
    }

    private static void chevron(PoseStack p, VertexConsumer out, Vector3d v, int colour, double size) {
        var tip = new Vector3d(v).add(size, 0, 0);
        line(p, out, new Vector3d(v).add(-size, 0, size * .65), tip, colour);
        line(p, out, tip, new Vector3d(v).add(-size, 0, -size * .65), colour);
    }

    private static void line(PoseStack stack, VertexConsumer out, Vector3d a, Vector3d b, int color) {
        var pose = stack.last();
        var n = new Vector3d(b).sub(a).mul(1, .45, 1).normalize();
        for (var v : new Vector3d[] {a, b})
            out.vertex(pose.pose(), (float) v.x, (float) (v.y * .45), (float) v.z)
                    .color(color >> 16 & 255, color >> 8 & 255, color & 255, 220)
                    .normal(pose.normal(), (float) n.x, (float) n.y, (float) n.z)
                    .endVertex();
    }
}
