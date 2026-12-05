package shipwrights.genesis.compat.vs;

import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.core.internal.world.VsiServerShipWorld;

import java.util.ArrayList;
import java.util.List;

final class ProjectionBatch {
    record Pose(Vector3dc position, Quaterniondc rotation, Vector3dc velocity, Vector3dc spin) {
        Pose {
            position = new Vector3d(position);
            rotation = new Quaterniond(rotation);
            velocity = new Vector3d(velocity);
            spin = new Vector3d(spin);
        }
        static Pose of(ServerShip s) {
            return new Pose(s.getTransform().getPositionInWorld(), s.getTransform().getShipToWorldRotation(),
                    s.getVelocity(), s.getAngularVelocity());
        }
        boolean matches(Pose other) {
            return position.distance(other.position) <= Math.max(1e-7, 8 * Math.ulp(position.length()))
                    && velocity.distance(other.velocity) <= 1e-6 && spin.distance(other.spin) <= 1e-6
                    && Math.abs(Math.abs(rotation.dot(other.rotation)) - 1) <= 1e-7;
        }
    }
    interface Member {
        void write(boolean rollback);
        boolean matches(boolean rollback);
    }
    static Member member(VsiServerShipWorld world, ServerShip s, String dimension, Pose next) {
        Pose original = Pose.of(s);
        return new Member() {
            public void write(boolean rollback) {
                var p = rollback ? original : next;
                if (!dimension.equals(s.getChunkClaimDimension()))
                    throw new IllegalStateException("Projection dimension changed");
                ShipTeleport.teleport(world, s, p.position, p.rotation, p.velocity, p.spin, dimension, false);
            }
            public boolean matches(boolean rollback) {
                return dimension.equals(s.getChunkClaimDimension()) && (rollback ? original : next).matches(Pose.of(s));
            }
        };
    }
    static final class Partial extends IllegalStateException {
        Partial(Throwable cause) {
            super("Partial orbital projection", cause);
        }
    }
    static void apply(List<Member> members) {
        apply(members, null);
    }
    static void apply(List<Member> members, MutationBudget budget) {
        var attempted = new ArrayList<Member>();
        try {
            for (var member : members) {
                attempted.add(member);
                if (budget != null) budget.charge(1);
                member.write(false);
            }
            for (var member : members)
                if (!member.matches(false)) throw new IllegalStateException("Projection mismatch");
        } catch (RuntimeException failure) {
            for (int i = attempted.size() - 1; i >= 0; i--) try {
                    if (budget != null) budget.charge(1);
                    attempted.get(i).write(true);
                } catch (RuntimeException rollback) {
                    failure.addSuppressed(rollback);
                }
            try {
                for (var member : members)
                    if (!member.matches(true)) throw new Partial(failure);
            } catch (Partial partial) {
                throw partial;
            } catch (RuntimeException verify) {
                failure.addSuppressed(verify);
                throw new Partial(failure);
            }
            throw failure;
        }
    }
}
