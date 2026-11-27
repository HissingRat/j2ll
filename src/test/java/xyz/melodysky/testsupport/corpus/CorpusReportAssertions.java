package xyz.melodysky.testsupport.corpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.List;

final class CorpusReportAssertions {
    private CorpusReportAssertions() {}

    static void assertRequiredSuccessReports(CorpusRunResult run) {
        assertEquals(List.of(
                "artifact-audit.json",
                "diagnostics.json",
                "field-internalization-report.json",
                "index.json",
                "known-blockers.json",
                "lowering-report.json",
                "opcode-support-matrix.json",
                "packaging-report.json",
                "protection-report.json",
                "release-readiness.json",
                "skipped-method-report.json",
                "summary.json",
                "summary.md",
                "support-matrix.json",
                "symbol-audit.json"), run.reportPaths().reports().keySet().stream().toList());
        run.reportPaths().reports().forEach((name, path) -> assertTrue(Files.isRegularFile(path), name));
    }
}
