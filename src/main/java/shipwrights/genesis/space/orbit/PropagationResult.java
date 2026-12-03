package shipwrights.genesis.space.orbit;

import java.util.Optional;

public sealed interface PropagationResult {
    record Success(StateVector state) implements PropagationResult {}

    /// The last valid state is the input state, or empty if that state was invalid.
    record Failure(Reason reason, Optional<StateVector> lastValid, String diagnostic) implements PropagationResult {}

    enum Reason {
        INVALID_MU, NONFINITE_INPUT, SINGULAR_RADIUS, COLLISION, NUMERIC_RANGE, NO_CONVERGENCE
    }
}
