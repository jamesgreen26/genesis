package shipwrights.genesis.compat.vs;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3dc;
import org.joml.primitives.AABBdc;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

import java.util.function.Predicate;

final class JumpPlacement {
    private JumpPlacement() {}

    static AABB destination(ServerShip ship, Vector3dc target) {
        AABBdc box = ship.getWorldAABB();
        var p = ship.getTransform().getPositionInWorld();
        return new AABB(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())
                .move(target.x() - p.x(), target.y() - p.y(), target.z() - p.z());
    }

    static boolean clear(ServerLevel level, ServerShip ship, AABB box) {
        return clear(box, b -> {
                    int x0 = Math.floorDiv((int) Math.floor(b.minX - 1e-7) - 1, 16);
                    int z0 = Math.floorDiv((int) Math.floor(b.minZ - 1e-7) - 1, 16);
                    int x1 = Math.floorDiv((int) Math.floor(b.maxX + 1e-7) + 1, 16);
                    int z1 = Math.floorDiv((int) Math.floor(b.maxZ + 1e-7) + 1, 16);
                    var border = level.getWorldBorder();
                    if ((long) (x1 - x0 + 1) * (z1 - z0 + 1) > 4096 || b.minX < border.getMinX() || b.maxX > border.getMaxX()
                            || b.minZ < border.getMinZ() || b.maxZ > border.getMaxZ()) return false;
                    for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++)
                        if (level.getChunkSource().getChunkNow(x, z) == null) return false;
                    return true;
                },
                b -> level.getBlockCollisions(null, b).iterator().hasNext(), b -> {
                    for (var other : VSGameUtilsKt.getShipObjectWorld(level).getAllShips()) {
                        if (other.getId() == ship.getId() || !other.getChunkClaimDimension().equals(ship.getChunkClaimDimension())) continue;
                        var o = other.getWorldAABB();
                        if (b.intersects(o.minX(), o.minY(), o.minZ(), o.maxX(), o.maxY(), o.maxZ())) return true;
                    }
                    return false;
                });
    }

    static boolean clear(AABB b, Predicate<AABB> loaded, Predicate<AABB> blocks, Predicate<AABB> ships) {
        return Double.isFinite(b.getSize()) && b.getSize() > 0 && b.getXsize() * b.getYsize() * b.getZsize() < 1e8 && loaded.test(b) && !blocks.test(b) && !ships.test(b);
    }
}
