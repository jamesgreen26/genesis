package shipwrights.genesis.space.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.MultiBufferSource;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Quaternionf;
import java.util.List;
import java.util.OptionalDouble;

final class OrreryGeometry extends RenderType {
    private OrreryGeometry(String name, VertexFormat f, VertexFormat.Mode m, int size, boolean crumble, boolean sort,
            Runnable setup, Runnable end) {
        super(name, f, m, size, crumble, sort, setup, end);
    }
    static final int VESSEL = 0x9bffff;
    static final RenderType LINES = create("orrery_lines", DefaultVertexFormat.POSITION_COLOR_NORMAL,
            VertexFormat.Mode.LINES, 256, false, false,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_LINES_SHADER)
                    .setLineState(new LineStateShard(OptionalDouble.empty()))
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .createCompositeState(false));
    private static final RenderType DISC = material("orrery_disc", false);
    static final RenderType LIGHT = material("orrery_light", true);
    private static RenderType material(String name, boolean additive) {
        return create(name, DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 16384, false, !additive,
                CompositeState.builder()
                        .setShaderState(POSITION_COLOR_SHADER)
                        .setDepthTestState(LEQUAL_DEPTH_TEST)
                        .setWriteMaskState(COLOR_WRITE)
                        .setTransparencyState(additive ? LIGHTNING_TRANSPARENCY : TRANSLUCENT_TRANSPARENCY)
                        .setCullState(NO_CULL)
                        .createCompositeState(false));
    }
    static OrreryRibbon ribbon(PoseStack pose, VertexConsumer out, double width, int colour, int alpha) {
        var eye = new Vector3d(pose.last().pose().origin(new Vector3f()));
        return new OrreryRibbon(eye, width, (a, b, c, d, lo, hi) -> {
            vertex(pose, out, a.x(), a.y(), a.z(), colour, (int) (alpha * lo));
            vertex(pose, out, b.x(), b.y(), b.z(), colour, (int) (alpha * lo));
            vertex(pose, out, c.x(), c.y(), c.z(), colour, (int) (alpha * hi));
            vertex(pose, out, d.x(), d.y(), d.z(), colour, (int) (alpha * hi));
        });
    }
    static void beacon(PoseStack pose, MultiBufferSource buffers, Vector3d at, double radius, int colour, boolean own) {
        pose.pushPose();
        pose.translate(at.x, at.y * .45, at.z);
        pose.mulPose(pose.last().pose().getNormalizedRotation(new Quaternionf()).invert());
        var disc = buffers.getBuffer(DISC);
        var points = new Vector3d[24];
        for (int i = 0; i < points.length; i++) {
            double theta = i * Math.PI * 2 / points.length;
            points[i] = new Vector3d(Math.cos(theta) * radius, Math.sin(theta) * radius, 0);
        }
        for (int i = 0; i < points.length; i++) {
            var a = points[i];
            var b = points[(i + 1) % points.length];
            int alpha = own ? 248 : 170;
            vertex(pose, disc, 0, 0, 0, 0xffffff, alpha);
            vertex(pose, disc, a.x, a.y, 0, 0xffffff, alpha);
            vertex(pose, disc, b.x, b.y, 0, 0xffffff, alpha);
            vertex(pose, disc, 0, 0, 0, 0xffffff, alpha);
        }
        var material = buffers.getBuffer(LIGHT);
        var glow = ribbon(pose, material, radius * .29, colour, 60);
        var edge = ribbon(pose, material, radius * .14, colour, own ? 185 : 125);
        for (var p : points) p.mul(1.12, 1.12 / .45, 1);
        for (int i = 0; i < points.length; i++) {
            var a = points[i];
            var b = points[(i + 1) % points.length];
            glow.add(a, b);
            edge.add(a, b);
        }
        glow.close();
        edge.close();
        pose.popPose();
    }

    static final double DATUM = -.31;
    static void arc(PoseStack stack, VertexConsumer out, double radius, double width, double y, double from, double to,
            int colour, int alpha) {
        double c = Math.cos(from), s = Math.sin(from), d = Math.cos(to), t = Math.sin(to);
        vertex(stack, out, c * radius, y, s * radius, colour, alpha);
        vertex(stack, out, c * (radius + width), y, s * (radius + width), colour, alpha);
        vertex(stack, out, d * (radius + width), y, t * (radius + width), colour, alpha);
        vertex(stack, out, d * radius, y, t * radius, colour, alpha);
    }
    static void survey(PoseStack stack, VertexConsumer out, boolean detail) {
        int n = detail ? 96 : 48;
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n, b = 2 * Math.PI * (i + 1) / n;
            arc(stack, out, 0, 1.49, DATUM, a, b, 0x176db7, 20);
            if (i % 8 != 7) arc(stack, out, 1.46, .027, DATUM + .002, a, b, 0x53cdeb, 155);
            if (!detail) continue;
            if (i % 12 < 8) arc(stack, out, 1.39, .009, DATUM + .004, a, b, 0x50bfea, 95);
            for (int ring = 1; ring < 5; ring++)
                if (i % 24 != 0) arc(stack, out, ring * .28, .006, DATUM + .003, a, b, 0x338cbd, 68);
            double start = i % 8 == 0 ? .18 : i % 4 == 0 ? 1.22 : 1.36;
            arc(stack, out, start, 1.46 - start, DATUM + .006, a, a + (i % 8 == 0 ? .006 : .009), 0x53bada,
                    i % 8 == 0 ? 88 : 130);
        }
    }
    private static void vertex(PoseStack p, VertexConsumer v, double x, double y, double z, int colour, int alpha) {
        v.vertex(p.last().pose(), (float) x, (float) y, (float) z)
                .color(colour >> 16 & 255, colour >> 8 & 255, colour & 255, alpha)
                .endVertex();
    }
}
