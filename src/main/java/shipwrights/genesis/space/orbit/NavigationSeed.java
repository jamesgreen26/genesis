package shipwrights.genesis.space.orbit;

import java.util.Optional;

public record NavigationSeed(long ship, long sequence, long revision, Epoch sky, boolean cycling, Optional<String> primary,
                             StateVector relative) {}
