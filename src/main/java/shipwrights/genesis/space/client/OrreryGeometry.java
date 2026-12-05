package shipwrights.genesis.space.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderType;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Quaternionf;
import java.util.List;

final class OrreryGeometry extends RenderType {
    private OrreryGeometry(String name, VertexFormat f, VertexFormat.Mode m, int size, boolean crumble, boolean sort,
            Runnable setup, Runnable end) {
        super(name, f, m, size, crumble, sort, setup, end);
    }
    static final int VESSEL = 0x9bffff;
    static final RenderType LIGHT = material("orrery_light", true);
    private static RenderType material(String name, boolean additive) {
        return create(name, DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 16384, false, !additive,
                CompositeState.builder()
                        .setShaderState(POSITION_COLOR_SHADER)
                        .setDepthTestState(LEQUAL_DEPTH_TEST)
                        .setWriteMaskState(COLOR_WRITE)
                        .setTransparencyState(additive ? LIGHTNING_TRANSPARENCY : TRANSLUCENT_TRANSPARENCY)
                        .setCullState(NO_CULL)
                        .setOutputState(ITEM_ENTITY_TARGET)
                        .createCompositeState(false));
    }
    static OrreryRibbon ribbon(PoseStack pose, VertexConsumer out, double width, int colour, int alpha) {
        var eye = new Vector3d(pose.last().pose().origin(new Vector3f()));
        return new OrreryRibbon(eye, width, (a, b, c, d) -> {
            for (var v : List.of(a, b, c, d)) vertex(pose, out, v.x(), v.y(), v.z(), colour, alpha);
        });
    }
    static void beacon(PoseStack pose, VertexConsumer out, Vector3d at, double radius, int colour) {
        pose.pushPose();
        pose.translate(at.x, at.y * .45, at.z);
        pose.mulPose(pose.last().pose().getNormalizedRotation(new Quaternionf()).invert());
        for (int i = 0; i < 24; i++) {
            double from = i * Math.PI / 12, to = (i + 1) * Math.PI / 12;
            discBand(pose, out, 0, radius, from, to, colour, 150);
            discBand(pose, out, radius * 1.12, radius * 1.32, from, to, colour, 200);
        }
        pose.popPose();
    }

    private static void discBand(PoseStack pose, VertexConsumer out, double inner, double outer,
                                 double from, double to, int colour, int alpha) {
        double x = Math.cos(from), y = Math.sin(from), u = Math.cos(to), v = Math.sin(to);
        vertex(pose, out, x * inner, y * inner, 0, colour, alpha);
        vertex(pose, out, x * outer, y * outer, 0, colour, alpha);
        vertex(pose, out, u * outer, v * outer, 0, colour, alpha);
        vertex(pose, out, u * inner, v * inner, 0, colour, alpha);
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
