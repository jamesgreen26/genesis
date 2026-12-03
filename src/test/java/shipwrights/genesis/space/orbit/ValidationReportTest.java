package shipwrights.genesis.space.orbit;

import org.junit.jupiter.api.Test;
import shipwrights.genesis.space.orbit.ValidationReport.Code;
import shipwrights.genesis.space.orbit.ValidationReport.Warning;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ValidationReportTest {
    @Test
    void reportOwnsAnImmutableCopyOfItsDiagnostics() {
        Warning warning = new Warning(Code.MISSING_PARENT, "moon", Optional.of("planet"));
        List<Warning> source = new ArrayList<>(List.of(warning));
        ValidationReport report = new ValidationReport(source);
        source.clear();
        assertEquals(List.of(warning), report.warnings());
        assertThrows(UnsupportedOperationException.class, () -> report.warnings().clear());
    }
}
