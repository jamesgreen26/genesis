package shipwrights.genesis.space.orbit;

import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

public record TravelFrame(Vector3dc center, Vector3dc velocity, Vector3dc spin) {
    public Vector3d velocityAt(Vector3dc position) {
        return spin.cross(position.sub(center, new Vector3d()), new Vector3d()).add(velocity);
    }

    public Vector3d launchVelocity(Quaterniondc rotation, Vector3dc position, Vector3dc local) {
        return rotation.transform(local, new Vector3d()).add(velocityAt(position));
    }

    public Vector3d landVelocity(Quaterniondc rotation, Vector3dc position, Vector3dc global) {
        return rotation.transform(global.sub(velocityAt(position), new Vector3d()));
    }

    public Vector3d launchSpin(Quaterniondc rotation, Vector3dc local) {
        return rotation.transform(local, new Vector3d()).add(spin);
    }

    public Vector3d landSpin(Quaterniondc rotation, Vector3dc global) {
        return rotation.transform(global.sub(spin, new Vector3d()));
    }
}
