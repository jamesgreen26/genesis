package shipwrights.genesis.space;

import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import shipwrights.genesis.space.math.Raycast;

import java.util.Map;

/// Observing a celestial: looking at it through a spyglass, keeping the crosshair on it for {@link #OBSERVE_TICKS},
/// which records it as a new page of the book and quill in the player's offhand (see {@link CelestialRecords}). Only celestials big enough in the sky to make out can be observed: not those so far away they're a speck.
///
/// The client tracks the observation and tells the server when it's done; the server checks it then with
/// {@link #sight}, against a slightly bigger cube, as its time and the player's rotation lag the client's.
public final class Observation {

    /// How long a celestial has to be kept under the crosshair to be recorded
    public static final int OBSERVE_TICKS = 60;

    /// How big a celestial has to look to be observed: the angle a face of its cube spans, seen face on. About a
    /// seventh of the height of the view through a spyglass, at the default field of view.
    private static final double MIN_APPARENT_SIZE = Math.toRadians(1.0);

    private Observation() {
    }

    /// The celestial under the crosshair
    ///
    /// @param largeEnough whether it looks big enough to be observed
    public record Sighting(ResourceLocation id, boolean largeEnough) {}

    /// The nearest celestial whose cube the line of sight from {@code eye} along {@code look} passes through, except
    /// the one being stood on; null if there's none.
    ///
    /// @param margin how much bigger than it is to take each celestial's cube to be, as a multiple of its size
    public static @Nullable Sighting sight(Level level, Vec3 eye, Vec3 look, float partialTick, double margin) {
        Registry<Celestial> celestials = level.registryAccess().registry(Celestial.REGISTRY_KEY).orElse(null);
        if (celestials == null) return null;

        Time time = Time.get(level, partialTick);
        VantagePoint vantagePoint = VantagePoint.get(level, time, new Vector3d(eye.x, eye.y, eye.z));
        if (!vantagePoint.isReal()) return null;
        Celestial standingOn = vantagePoint instanceof VantagePoint.OnCelestial oc ? oc.celestial() : null;

        // Positions are relative to the observer, so the line of sight starts at the origin
        Vector3d origin = new Vector3d();
        Vector3d direction = new Vector3d(look.x, look.y, look.z);
        Sighting nearest = null;
        double nearestDistance = Double.POSITIVE_INFINITY;
        for (Map.Entry<ResourceKey<Celestial>, Celestial> entry : celestials.entrySet()) {
            Celestial celestial = entry.getValue();
            if (celestial == standingOn) continue;

            SkyPosition sky = SkyPosition.of(celestials, celestial, vantagePoint, time, eye);
            double halfExtent = celestial.size() / 2;
            double reach = halfExtent * margin;
            double hit = Raycast.raycastOBB(origin, direction, new Vector3d(sky.position()),
                    new Matrix3d().rotation(sky.rotation()),
                    new Vector3d(-reach, -reach, -reach), new Vector3d(reach, reach, reach));
            if (hit >= nearestDistance) continue;

            double distance = sky.position().length();
            boolean largeEnough = distance <= halfExtent || 2 * Math.atan(halfExtent / distance) >= MIN_APPARENT_SIZE;
            nearest = new Sighting(entry.getKey().location(), largeEnough);
            nearestDistance = hit;
        }
        return nearest;
    }

    /// Whether there's a book to record an observation in
    public enum Book {
        /// A book and quill in the offhand, with room for another page
        READY,
        /// No book and quill in the offhand
        MISSING,
        /// A book and quill in the offhand, but with every page it can have
        FULL
    }

    /// Whether {@code player} has a book to record an observation in
    public static Book book(Player player) {
        ItemStack offhand = player.getOffhandItem();
        if (!offhand.is(Items.WRITABLE_BOOK)) return Book.MISSING;
        return CelestialRecords.hasRoom(offhand) ? Book.READY : Book.FULL;
    }
}
