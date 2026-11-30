package shipwrights.genesis.space;

import net.minecraft.core.Registry;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/// Where a celestial is relative to an observer, in the observer's world orientation: the same frame as an entity's
/// view vector. Shared by rendering and by anything on either side that needs to know where a celestial appears in the
/// sky, such as {@link Observation}.
///
/// @param position the celestial's centre, relative to the observer
/// @param rotation the celestial's orientation, in the observer's frame
public record SkyPosition(Vector3dc position, Quaterniondc rotation) {

    /// @param eye where the observer is: its real position in space, ignored when on a celestial, whose surface the
    ///            vantage point places the observer on
    public static SkyPosition of(Registry<Celestial> celestials, Celestial celestial, VantagePoint vantagePoint,
                                 Time time, Vec3 eye) {
        Vector3dc position = celestial.transformProvider().getPosition(celestials, time);
        Quaterniondc rotation = celestial.transformProvider().getRotation(celestials, time);

        // In space: celestials are at absolute positions, so subtract the observer's position
        if (vantagePoint instanceof VantagePoint.InSpace) {
            return new SkyPosition(new Vector3d(position).sub(eye.x, eye.y, eye.z), rotation);
        }

        // On a celestial: transform by the inverse of the vantage point
        Quaterniond inverseVantageRot = new Quaterniond(vantagePoint.getRotation()).conjugate();
        Vector3d relativePos = inverseVantageRot.transform(new Vector3d(position).sub(vantagePoint.getPosition()));
        return new SkyPosition(relativePos, new Quaterniond(inverseVantageRot).mul(rotation));
    }
}
