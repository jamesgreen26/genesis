package shipwrights.genesis.network;

import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import org.joml.Vector3d;
import shipwrights.genesis.space.orbit.NavigationView.Zoom;
import shipwrights.genesis.space.orbit.StateVector;

public record NavigationScene(Zoom zoom, int diameter, String target, String type, double pe, double ap,
        StateVector relative, List<Pip> pips, double elapsed, List<Trace> traces, double soi) {
    public enum Kind { BODY, STAR, SHIP, COAST }
    public record Pip(String id, Kind kind, float x, float y, float z) {}
    public record Trace(int pip, boolean start, short x, short y, short z) {}
    public static final NavigationScene EMPTY =
            new NavigationScene(Zoom.PRIMARY, 3, "", "", Double.NaN, Double.NaN, null, List.of(), 0, List.of(), 0);
    public NavigationScene {
        if (pips.size() > 24 || traces.size() > 96 || target.length() > 128 || type.length() > 16)
            throw new IllegalArgumentException("Oversized scene");
        int available = 1500 - 3 * (target.length() + type.length());
        var visible = new ArrayList<Pip>();
        for (var p : pips) {
            if (p.id.length() > 128 || (available -= 18 + 3 * p.id.length()) < 0) break;
            visible.add(p);
        }
        pips = List.copyOf(visible);
        traces = List.copyOf(traces);
    }
    int reserved() {
        int bytes = 106 + 7 * traces.size() + 3 * (target.length() + type.length());
        for (var p : pips) bytes += 18 + 3 * p.id.length();
        return bytes;
    }
    void encode(FriendlyByteBuf b) {
        b.writeDouble(elapsed).writeDouble(soi);
        b.writeEnum(zoom);
        b.writeByte(diameter);
        b.writeUtf(target, 128);
        b.writeUtf(type, 16);
        b.writeDouble(pe).writeDouble(ap).writeBoolean(relative != null);
        if (relative != null)
            for (var v : List.of(relative.position(), relative.velocity()))
                b.writeDouble(v.x()).writeDouble(v.y()).writeDouble(v.z());
        b.writeByte(traces.size());
        for (var t : traces)
            b.writeByte((t.start ? 128 : 0) | (t.pip < pips.size() ? t.pip + 1 : 0))
                    .writeShort(t.x)
                    .writeShort(t.y)
                    .writeShort(t.z);
        b.writeByte(pips.size());
        for (var p : pips) {
            b.writeUtf(p.id, 128);
            b.writeEnum(p.kind);
            b.writeFloat(p.x).writeFloat(p.y).writeFloat(p.z);
        }
    }
    static NavigationScene decode(FriendlyByteBuf b) {
        double elapsed = b.readDouble();
        if (!Double.isFinite(elapsed)) throw new DecoderException("Invalid stamp");
        double soi = b.readDouble();
        if (!(soi >= 0)) throw new DecoderException("Invalid SOI");
        var zoom = b.readEnum(Zoom.class);
        int diameter = b.readUnsignedByte();
        if (diameter < 2 || diameter > 6) throw new DecoderException("Invalid diameter");
        String target = b.readUtf(128), type = b.readUtf(16);
        double pe = b.readDouble(), ap = b.readDouble();
        var relative = b.readBoolean() ? new StateVector(vec(b), vec(b)) : null;
        int size = b.readUnsignedByte();
        if (size > 96) throw new DecoderException("Invalid trace count");
        var traces = new ArrayList<Trace>(size);
        for (int i = 0; i < size; i++) {
            int flags = b.readUnsignedByte(), pip = (flags & 127) - 1;
            if (pip >= 24) throw new DecoderException("Invalid trace owner");
            traces.add(new Trace(pip, (flags & 128) != 0, b.readShort(), b.readShort(), b.readShort()));
        }
        int count = b.readUnsignedByte();
        if (count > 24) throw new DecoderException("Invalid pip count");
        var pips = new ArrayList<Pip>(count);
        for (int i = 0; i < count; i++) {
            var p = new Pip(b.readUtf(128), b.readEnum(Kind.class), b.readFloat(), b.readFloat(), b.readFloat());
            if (!Float.isFinite(p.x) || !Float.isFinite(p.y) || !Float.isFinite(p.z))
                throw new DecoderException("Invalid pip");
            pips.add(p);
        }
        return new NavigationScene(zoom, diameter, target, type, pe, ap, relative, pips, elapsed, traces, soi);
    }
    private static Vector3d vec(FriendlyByteBuf b) {
        var v = new Vector3d(b.readDouble(), b.readDouble(), b.readDouble());
        if (!v.isFinite()) throw new DecoderException("Nonfinite target vector");
        return v;
    }
}
