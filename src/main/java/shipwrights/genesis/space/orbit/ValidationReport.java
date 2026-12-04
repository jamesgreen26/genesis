package shipwrights.genesis.space.orbit;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record ValidationReport(List<Warning> warnings) {
    public ValidationReport {
        warnings = List.copyOf(warnings);
    }

    public record Warning(Code code, String bodyId, Optional<String> relatedBodyId) {
        public Warning {
            Objects.requireNonNull(code);
            Objects.requireNonNull(bodyId);
            Objects.requireNonNull(relatedBodyId);
        }
    }

    public enum Code {
        DUPLICATE_ID,
        MISSING_PARENT,
        UNAVAILABLE_MOTION,
        CYCLE,
        INVALID_MU,
        INVALID_MINIMUM_RADIUS,
        INVALID_ARRIVAL_RADIUS,
        INVALID_SOI,
        INVALID_ORBIT,
        NO_HIERARCHY_OR_SOI,
        SOI_BELOW_MINIMUM_RADIUS,
        SOI_EXCEEDS_PARENT,
        POSSIBLE_SIBLING_OVERLAP
    }
}
