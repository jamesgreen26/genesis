package shipwrights.genesis.space.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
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
import java.util.Locale;
import java.util.ArrayList;
import shipwrights.genesis.network.NavigationScene.Pip;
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
        OrreryGeometry.survey(stack, buffers.getBuffer(OrreryGeometry.LIGHT), near);
        var lines = buffers.getBuffer(RenderType.lines());
        if (unavailable) {
            captionPose(stack);
            caption(stack, buffers, "Forecast unavailable", 0, 0xffffce95);
            stack.popPose();
            return;
        }
        var scene = packet.scene();
        if (near) {
            var track = OrreryGeometry.ribbon(stack, buffers.getBuffer(OrreryGeometry.LIGHT), .006, 0xb8a6bd, 162);
            Vector3d last = null;
            for (var t : scene.traces()) {
                var v = new Vector3d(t.x(), t.y(), t.z()).mul(1.5 / 32767);
                if (t.start())
                    track.close();
                else if (last != null)
                    track.add(last, v);
                last = v;
            }
            track.close();
            lines = buffers.getBuffer(RenderType.lines());
        }
        for (var pip : scene.pips()) {
            var v = new Vector3d(pip.x(), pip.y(), pip.z()).mul(1.5);
            boolean vessel = pip.kind() == Kind.SHIP || pip.kind() == Kind.COAST;
            if (near) stem(stack, lines, v, 0x498aa2);
            if (!vessel && !near) chevron(stack, lines, v, 0x72c6e6, .025);
        }
        if (near) celestials.draw(stack, p.getLevel().registryAccess().registryOrThrow(Celestial.REGISTRY_KEY), packet);
        var ribbon = buffers.getBuffer(OrreryGeometry.LIGHT);
        var points = packet.path().points();
        for (var pip : scene.pips())
            if (pip.kind() == Kind.SHIP || pip.kind() == Kind.COAST)
                OrreryGeometry.beacon(stack, ribbon, new Vector3d(pip.x(), pip.y(), pip.z()).mul(1.5), .029,
                        pip.kind() == Kind.COAST ? 0xbd8dd8 : 0x7fa59d);
        var ship = map(points.get(0), packet.range());
        var old = p.previous;
        double now = scene.elapsed();
        if (old != null && old.scene().zoom() == scene.zoom() && old.scene().elapsed() <= now
                && old.ship() == packet.ship() && old.primary().equals(packet.primary())
                && old.range() == packet.range() && !old.path().points().isEmpty() && packet.cycling() == old.cycling()
                && Math.abs(packet.sky().since(old.sky()) - (packet.cycling() ? (packet.tick() - old.tick()) / 20d : 0))
                        <= .15) {
            double t = Math.min(
                    1, (p.getLevel().getGameTime() - p.received + partial) / Math.max(1, packet.tick() - old.tick()));
            now = old.scene().elapsed() + t * (now - old.scene().elapsed());
            if (scene.zoom() != Zoom.LOCAL) ship = map(old.path().points().get(0), old.range()).lerp(ship, t);
        }
        if (ship.length() <= 1.5) OrreryGeometry.beacon(stack, ribbon, ship, .055, OrreryGeometry.VESSEL);
        var core = OrreryGeometry.ribbon(stack, ribbon, .011, OrreryGeometry.VESSEL, 242);
        var halo = OrreryGeometry.ribbon(stack, ribbon, .027, 0x18b8ff, 65);
        Vector3d last = null, exit = null, exitDirection = null;
        double spacing = .34, untilArrow = spacing * .5;
        var arrows = new ArrayList<Vector3d[]>();
        for (var point : points) {
            var v = map(point, packet.range());
            if (last != null) {
                var clip = OrreryRibbon.clip(last, v, 1.44);
                if (clip != null) {
                    core.add(clip.a(), clip.b());
                    halo.add(clip.a(), clip.b());
                    var dir = clip.b().sub(clip.a(), new Vector3d());
                    double length = dir.length();
                    if (length > 0) {
                        dir.div(length);
                        while (untilArrow <= length) {
                            if (arrows.size() < 20)
                                arrows.add(new Vector3d[] {
                                        clip.a().fma(untilArrow, dir, new Vector3d()), new Vector3d(dir)});
                            untilArrow += spacing;
                        }
                        untilArrow -= length;
                        if (clip.exit() && exit == null) {
                            exit = new Vector3d(clip.b());
                            exitDirection = new Vector3d(dir);
                        }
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
        }
        lines = buffers.getBuffer(RenderType.lines());
        if (ship.length() <= 1.5) {
            stem(stack, lines, ship, 0x71c7d7);
        }
        for (var arrow : arrows)
            if (near) forward(stack, lines, arrow[0], arrow[1], .041, 0x96fdff);
        if (exit != null)
            forward(stack, lines, exit.fma(-.06, exitDirection, new Vector3d()), exitDirection, .07, 0xf3e5b5);
        int gaze = -1;
        double nearest = Double.POSITIVE_INFINITY;
        var mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.getMainCamera();
        double wall = mc.hitResult == null ? Double.POSITIVE_INFINITY
                                           : mc.hitResult.getLocation().distanceTo(camera.getPosition());
        for (var marker : packet.path().markers()) {
            var v = map(points.get(marker.point()), packet.range());
            if (v.length() > 1.5) continue;
            eventShape(stack, lines, v, marker.kind());
            var q = stack.last().pose().transformPosition(
                    (float) v.x, (float) (v.y * .45), (float) v.z, new Vector3f());
            double radius = .075 * diameter / 3, disc = radius * radius - q.x * q.x - q.y * q.y;
            if (disc >= 0) {
                double d = -q.z - Math.sqrt(disc);
                if (d >= 0 && d <= wall && d < nearest) {
                    nearest = d;
                    gaze = packet.path().markers().indexOf(marker);
                }
            }
        }
        if (near) {
            var font = Minecraft.getInstance().font;
            String primary = packet.primary().isEmpty() ? "Inertial" : shortName(font, packet.primary(), 95);
            var eye = stack.last().pose().origin(new Vector3f());
            var rim = new Vector3d(eye.x, 0, eye.z);
            if (rim.lengthSquared() < 1e-6) rim.set(0, 0, 1);
            rim.normalize(1.18);
            boolean controls = distance < 1.9
                    || mc.hitResult instanceof BlockHitResult h && p.getBlockPos().equals(h.getBlockPos());
            String viewName = switch (scene.zoom()) {
                case PRIMARY -> "SOI";
                case SYSTEM -> "System (log)";
                case LOCAL -> "Local";
            };
            String apses = Double.isNaN(scene.pe())
                    ? ""
                    : ("CIRCULAR".equals(scene.type()) ? "  r " : "  Pe ") + number(scene.pe());
            if (Double.isFinite(scene.ap())) apses += " / Ap " + number(scene.ap());
            tag(stack, buffers, rim, OrreryGeometry.DATUM + .07, .0085f,
                    viewName + "  /  " + primary + "  /  " + scene.type().toLowerCase(Locale.ROOT), 0xffb6f5ff);
            tag(stack, buffers, rim, OrreryGeometry.DATUM - .038, .0074f,
                    apses.isEmpty() ? "Y x0.45" : apses + " b  |  Y x0.45", 0xff80bbd9);
            if (controls)
                tag(stack, buffers, rim, OrreryGeometry.DATUM - .24, .0065f,
                        "Top zoom  /  E size  /  N events  /  W,S target", 0xff9fc8de);
            boolean named = false;
            for (var pip : scene.pips())
                if ((pip.kind() == Kind.BODY || pip.kind() == Kind.STAR) && !named
                        && (pip.id().equals(scene.target()) || aimsAt(stack, pip, wall))) {
                    var v = new Vector3d(pip.x(), pip.y(), pip.z()).mul(1.5);
                    named = true;
                    tag(stack, buffers, v, .19, .0075f,
                            shortName(font, pip.id().substring(pip.id().indexOf(':') + 1), 80), 0xffa6d6eb);
                }
            var end = points.get(points.size() - 1);
            tag(stack, buffers, rim, OrreryGeometry.DATUM - .14, .007f,
                    "No thrust / " + endText(packet) + " +" + number(end.time()) + " s",
                    packet.path().truncated() ? 0xffe5ca97 : 0xff9ddfe9);
            if (scene.zoom() == Zoom.PRIMARY && scene.soi() > packet.range() && Double.isFinite(scene.soi())) {
                var far = new Vector3d(rim).negate().normalize(1.37);
                tag(stack, buffers, far, OrreryGeometry.DATUM + .03, .007f,
                        "SOI beyond rim / " + number(scene.soi()) + " b", 0xff9daebe);
            }
            if (!packet.path().markers().isEmpty()) {
                int selected = gaze >= 0 ? gaze : Math.floorMod(p.detail, packet.path().markers().size());
                var marker = packet.path().markers().get(selected);
                var point = points.get(marker.point());
                var v = map(point, packet.range());
                if (v.length() > 1.47) v.normalize(1.47);
                tag(stack, buffers, v, .19, .009f,
                        marker.kind() + " " + shortName(font, marker.body(), 85) + " +"
                                + number(Math.max(0, point.time() + scene.elapsed() - now)) + " s",
                        0xffffce95);
            }
            if (!scene.target().isEmpty()) {
                var opposite = new Vector3d(rim).negate();
                var relative = scene.relative();
                tag(stack, buffers, opposite, .30, .0085f, "Target / " + shortName(font, scene.target(), 112),
                        0xffaae9cc);
                if (relative != null) {
                    var r = relative.position();
                    var v = relative.velocity();
                    double d = r.length();
                    tag(stack, buffers, opposite, .20, .008f, "r " + vector(r) + " b | Range " + number(d), 0xffb1dfd6);
                    tag(stack, buffers, opposite, .10, .008f,
                            "v " + vector(v) + " b/s" + (d > 0 ? " | Closing " + number(-r.dot(v) / d) : ""),
                            0xffb1dfd6);
                } else
                    tag(stack, buffers, opposite, .20, .008f, "No certified sample", 0xffb1dfd6);
            }
        }
        stack.popPose();
    }

    private static boolean aimsAt(PoseStack pose, Pip p, double wall) {
        var at = pose.last().pose().transformPosition(p.x() * 1.5f, p.y() * .675f, p.z() * 1.5f, new Vector3f());
        return at.z < 0 && -at.z <= wall && at.x * at.x + at.y * at.y < .0064;
    }
    private static String endText(NavigationPacket p) {
        return switch (p.path().end()) {
            case PERIOD -> "Forecast ends (1 orbit)";
            case CONTACT, HORIZON -> "Forecast ends";
            case PRECISION -> "Precision limit";
            case POINTS -> "Point limit";
            case PACKET -> "Frame byte limit";
            case SEARCH -> "Event search limit";
            case EVALUATIONS -> "Evaluation limit";
            case EVENTS -> "Event limit";
            case COMPUTE -> "Compute limit";
            case UNCERTAIN -> "Unresolved contact";
        };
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
    private static void forward(PoseStack s, VertexConsumer lines, Vector3d v, Vector3d d, double r, int c) {
        if (d.lengthSquared() < 1e-16) d.set(1, 0, 0);
        d.normalize();
        var side =
                new Vector3d(d).cross(Math.abs(d.y) > .9 ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0)).normalize();
        var tip = new Vector3d(v).fma(r, d);
        var base = new Vector3d(v).fma(-r, d);
        var left = new Vector3d(base).fma(r * .7, side);
        var right = new Vector3d(base).fma(-r * .7, side);
        line(s, lines, left, tip, c);
        line(s, lines, tip, right, c);
        line(s, lines, left, right, c);
    }
    private static void eventShape(PoseStack s, VertexConsumer lines, Vector3d v, EventFinder.Kind kind) {
        int c = switch (kind) {
            case ARRIVAL -> 0xffda79;
            case EXIT -> 0xffb575;
            case ENTRY -> 0x84ebaf;
            case MINIMUM_RADIUS -> 0xff6d74;
        };
        var top = new Vector3d(v).add(0, .17, 0);
        var bottom = new Vector3d(v).add(0, -.17, 0);
        for (int i = 0; i < 8; i += 2) {
            var a = radial(v, .065, i);
            line(s, lines, a, radial(v, .065, i + 2), c);
            if (kind != EventFinder.Kind.ENTRY) line(s, lines, a, top, c);
            if (kind != EventFinder.Kind.EXIT) line(s, lines, a, bottom, c);
            if (kind == EventFinder.Kind.MINIMUM_RADIUS) line(s, lines, a, radial(v, .065, i + 4), c);
        }
    }

    private static String shortName(Font font, String id, int width) {
        if (font.width(id) <= width) return id;
        return font.plainSubstrByWidth(id.substring(id.indexOf(':') + 1), width);
    }

    private static void captionPose(PoseStack stack) {
        stack.translate(0, 1.15, 0);
        stack.mulPose(stack.last().pose().getNormalizedRotation(new Quaternionf()).invert());
        stack.scale(.013f, -.013f, -.013f);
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

    private static String number(double v) {
        return String.format(Locale.ROOT, Math.abs(v) >= 1e6 ? "%.2g" : "%.1f", v);
    }
    private static String vector(Vector3dc v) {
        return number(v.x()) + ", " + number(v.y()) + ", " + number(v.z());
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
