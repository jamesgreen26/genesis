package shipwrights.genesis.compat.vs;

import com.mojang.logging.LogUtils;
import org.joml.Quaterniondc;
import org.joml.Vector3dc;
import org.slf4j.Logger;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.core.internal.VsiCore;
import org.valkyrienskies.core.internal.world.VsiServerShipWorld;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;

/// Teleports ships with whichever Valkyrien Skies is installed. Its {@code ShipTeleportData} is
/// {@code org.valkyrienskies.core.internal.ShipTeleportData} up to 2.4.11 and
/// {@code org.valkyrienskies.core.api.ships.ShipTeleportData} after, which changes the signatures of the method that
/// makes one and the method that takes one, so neither can be called directly. They're found here by name instead, and
/// the data is only ever handed from one to the other.
///
/// The later one also keeps the joints between ships itself, and expects ships that are joined to be teleported
/// together, by one call: its data has {@code shouldTeleportJointedShips}, on unless said otherwise, and the ships
/// joined to the one teleported are then moved with it, as one rigid body. Moving them one at a time instead leaves a
/// joint with a ship at only one end for a moment, which it takes for a joint to the world.
final class ShipTeleport {

    private static final Logger LOGGER = LogUtils.getLogger();

    /// {@code (VsiCore, position, rotation, velocity, omega, dimension, scale, positionInShip) -> data}
    private static final MethodHandle NEW_DATA;
    /// {@code (VsiServerShipWorld, ship, data) -> void}
    private static final MethodHandle TELEPORT;
    /// The data's type, if it's one that would move joined ships too, and otherwise null
    private static final Class<?> MOVES_JOINED;
    private static final String MOVES_JOINED_GETTER = "getShouldTeleportJointedShips";

    static {
        MethodHandle newData = null;
        MethodHandle teleport = null;
        Class<?> movesJoined = null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Method make = find(VsiCore.class, "newShipTeleportData", Vector3dc.class, Quaterniondc.class,
                    Vector3dc.class, Vector3dc.class, String.class, Double.class, Vector3dc.class);
            Method take = find(VsiServerShipWorld.class, "teleportShip", ServerShip.class, make.getReturnType());
            newData = lookup.unreflect(make).asType(MethodType.methodType(Object.class, VsiCore.class, Vector3dc.class,
                    Quaterniondc.class, Vector3dc.class, Vector3dc.class, String.class, Double.class, Vector3dc.class));
            teleport = lookup.unreflect(take).asType(MethodType.methodType(void.class, VsiServerShipWorld.class,
                    ServerShip.class, Object.class));
            Class<?> data = make.getReturnType();
            if (data.isInterface() && hasMethod(data, MOVES_JOINED_GETTER)) movesJoined = data;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            LOGGER.error("This version of Valkyrien Skies can't teleport ships the way Genesis knows how to, so ships "
                    + "won't travel between space and celestials", e);
        }
        NEW_DATA = newData;
        TELEPORT = teleport;
        MOVES_JOINED = movesJoined;
    }

    private ShipTeleport() {
    }

    /// Whether the installed Valkyrien Skies has a way of teleporting ships that's known here
    static boolean isAvailable() {
        return TELEPORT != null;
    }

    /// Whether the installed Valkyrien Skies can move the ships joined to one along with it
    static boolean movesJoinedShips() {
        return MOVES_JOINED != null;
    }

    /// Puts {@code ship} at {@code position} in {@code dimension}, a Valkyrien Skies dimension id, turned to
    /// {@code rotation} and moving at {@code velocity} and {@code omega}, keeping its scale. {@code withJoined} moves
    /// the ships joined to it too, keeping their places relative to it, and needs {@link #movesJoinedShips()}: without
    /// it only {@code ship} is moved. Only to be called when {@link #isAvailable()}
    static void teleport(VsiServerShipWorld shipWorld, ServerShip ship, Vector3dc position, Quaterniondc rotation,
                         Vector3dc velocity, Vector3dc omega, String dimension, boolean withJoined) {
        if (withJoined && MOVES_JOINED == null) {
            throw new IllegalStateException("This version of Valkyrien Skies can't move joined ships together");
        }
        try {
            Object data = NEW_DATA.invokeExact(VSGameUtilsKt.getVsCore(), position, rotation, velocity, omega,
                    dimension, (Double) null, (Vector3dc) null);
            if (MOVES_JOINED != null) data = movingJoined(data, withJoined);
            TELEPORT.invokeExact(shipWorld, ship, data);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /// {@code data}, but moving the ships joined to the one it's given for only if {@code withJoined}. Valkyrien Skies
    /// has no way of making it so, and does the same itself where it wants this
    private static Object movingJoined(Object data, boolean withJoined) {
        return Proxy.newProxyInstance(MOVES_JOINED.getClassLoader(), new Class<?>[]{MOVES_JOINED},
                (proxy, method, arguments) -> {
                    if (method.getName().equals(MOVES_JOINED_GETTER) && method.getParameterCount() == 0) {
                        return withJoined;
                    }
                    try {
                        return method.invoke(data, arguments);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static boolean hasMethod(Class<?> owner, String name) {
        try {
            owner.getMethod(name);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /// The public instance method of {@code owner} called {@code name} taking {@code parameters}, whatever it returns
    private static Method find(Class<?> owner, String name, Class<?>... parameters) throws NoSuchMethodException {
        Method method = owner.getMethod(name, parameters);
        if (Modifier.isStatic(method.getModifiers())) throw new NoSuchMethodException(owner.getName() + "." + name);
        return method;
    }
}
