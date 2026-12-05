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

final class ShipTeleport {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final MethodHandle NEW_DATA;
    private static final MethodHandle TELEPORT;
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

    static boolean isAvailable() {
        return TELEPORT != null;
    }

    static boolean movesJoinedShips() {
        return MOVES_JOINED != null;
    }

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

    private static Method find(Class<?> owner, String name, Class<?>... parameters) throws NoSuchMethodException {
        Method method = owner.getMethod(name, parameters);
        if (Modifier.isStatic(method.getModifiers())) throw new NoSuchMethodException(owner.getName() + "." + name);
        return method;
    }
}
