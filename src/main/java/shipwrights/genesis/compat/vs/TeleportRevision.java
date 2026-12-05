package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.impl.game.ships.PhysShipImpl;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

final class TeleportRevision {
    private final MethodHandle getter;
    private boolean warned;

    private TeleportRevision(MethodHandle getter) { this.getter = getter; }

    static TeleportRevision resolve() {
        try {
            for (String name : new String[]{"getLastShipTeleportId", "getLastShipTeleportId$impl"}) {
                try {
                    return new TeleportRevision(MethodHandles.publicLookup().findVirtual(PhysShipImpl.class, name, MethodType.methodType(int.class)));
                } catch (NoSuchMethodException ignored) {}
            }
            throw new NoSuchMethodException("No supported physics teleport revision getter");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            LogUtils.getLogger().warn("Orbital time jumps disabled: cannot resolve physics teleport acknowledgement: {}", failure.toString());
            return null;
        }
    }

    int read(PhysShip ship) {
        try { return (int) getter.invoke(ship); }
        catch (Throwable failure) {
            if (failure instanceof VirtualMachineError fatal) throw fatal;
            if (!warned) LogUtils.getLogger().warn("No physics teleport revision; uncertain travel intervals will be held",failure);
            warned = true;
            return Integer.MIN_VALUE;
        }
    }
}
