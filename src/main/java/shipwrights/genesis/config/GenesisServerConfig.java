package shipwrights.genesis.config;

import net.minecraftforge.common.ForgeConfigSpec;

public final class GenesisServerConfig {
    private static final ForgeConfigSpec.IntValue ORBITAL_PROJECTION_INTERVAL;
    private static final ForgeConfigSpec.IntValue MAX_COAST_MEMBERS;
    private static final ForgeConfigSpec.BooleanValue ORBITAL_MECHANICS;
    private static final ForgeConfigSpec.DoubleValue ORBITAL_GRAVITY_SPEED_CAP;
    private static final ForgeConfigSpec.DoubleValue CUSTOM_CELESTIAL_SPEED_BOUND;

    private static final ForgeConfigSpec.IntValue PROJECTOR_DIAMETER;
    public static int projectorDiameter() { return PROJECTOR_DIAMETER.get(); }

    public static final ForgeConfigSpec SPEC;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        ORBITAL_MECHANICS = builder
                .comment("Use orbital mechanics in this world. Takes effect on the next server start")
                .worldRestart()
                .define("orbitalMechanics", false);
        ORBITAL_GRAVITY_SPEED_CAP = builder
                .comment("Absolute ship speed in blocks per second above which orbital gravity may not accelerate a ship further")
                .defineInRange("orbitalGravitySpeedCap", 400.0, 0.0, Double.MAX_VALUE);
        CUSTOM_CELESTIAL_SPEED_BOUND = builder
                .comment("Custom providers must honor this inertial speed limit (blocks/s) unless they supply their own bound; sampling cannot certify it")
                .defineInRange("customCelestialSpeedBound", 1000.0, 0.0, Double.MAX_VALUE);
        ORBITAL_PROJECTION_INTERVAL = builder.comment("Ticks between distant orbital ship projection updates")
                .defineInRange("orbitalProjectionInterval", 5, 1, 200);
        MAX_COAST_MEMBERS = builder.comment("Maximum joined ships Genesis can claim as a single coasting group")
                .defineInRange("maxCoastGroupMembers",64,1,1024);
        PROJECTOR_DIAMETER = builder.defineInRange("maxProjectorDiameter", 6, 2, 6);
        SPEC = builder.build();
    }

    private GenesisServerConfig() {
    }

    public static int maxCoastGroupMembers(){return MAX_COAST_MEMBERS.get();}

    public static int orbitalProjectionInterval() { return ORBITAL_PROJECTION_INTERVAL.get(); }

    public static boolean orbitalMechanics() {
        return ORBITAL_MECHANICS.get();
    }

    public static double orbitalGravitySpeedCap() {
        return ORBITAL_GRAVITY_SPEED_CAP.get();
    }

    public static double customCelestialSpeedBound() {
        return CUSTOM_CELESTIAL_SPEED_BOUND.get();
    }
}
