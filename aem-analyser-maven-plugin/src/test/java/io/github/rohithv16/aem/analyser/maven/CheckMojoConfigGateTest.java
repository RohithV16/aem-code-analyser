package io.github.rohithv16.aem.analyser.maven;

import io.github.rohithv16.aem.analyser.core.config.AnalyserConfig;
import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import io.github.rohithv16.aem.analyser.core.model.report.Severity;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import org.apache.maven.plugin.MojoExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #110: the committed {@code gate:} block is the default for {@code aem-analyser:check}.
 *
 * <p>Before this the CLI and the Gradle task honoured {@code gate.failOn: NONE} while Maven gated
 * from its own parameter defaults, so the same tree was green on a laptop and red in the pipeline.
 * These tests drive the real seeding method: the file supplies defaults, an explicitly set
 * {@code aem-analyser.*} parameter still wins, and an invalid file value fails the build.
 */
class CheckMojoConfigGateTest {

    @TempDir
    Path root;

    @Test
    void committedFailOnNoneTurnsTheGateIntoAReportOnlyRun() throws Exception {
        CheckMojo mojo = mojo(gate("NONE", null, null, null, null, null, null));

        mojo.applyConfigGate(root);

        assertEquals("NONE", mojo.failOn);
        // The same report that fails the default gate must pass once the file's value is applied.
        AnalysisReport report = new AnalysisReport(root, Map.of(),
                List.of(violation(Severity.ERROR)), 1L);
        String threshold = CheckMojo.normaliseFailOn(mojo.failOn);
        assertTrue(CheckMojo.severityFailure(threshold, true, false, report).isEmpty());
    }

    @Test
    void anExplicitFailOnParameterWinsOverTheCommittedValue() throws Exception {
        CheckMojo mojo = mojo(gate("NONE", null, null, null, null, null, null));
        mojo.failOn = "ERROR";

        mojo.applyConfigGate(root);

        assertEquals("ERROR", mojo.failOn);
    }

    @Test
    void committedFailOnWarningSeedsTheWarningThreshold() throws Exception {
        CheckMojo mojo = mojo(gate(null, true, null, null, null, null, null));

        mojo.applyConfigGate(root);

        assertEquals("WARNING", mojo.failOn);
    }

    @Test
    void committedNumericGatesSeedTheUnsetParameters() throws Exception {
        CheckMojo mojo = mojo(gate(null, null, 20, 70.0, 7.5, null, null));

        mojo.applyConfigGate(root);

        assertEquals(20, mojo.maxWarnings);
        assertEquals(70.0, mojo.minCoverage);
        assertEquals(7.5, mojo.maxDuplication);
    }

    @Test
    void anExplicitNumericParameterWinsOverTheCommittedValue() throws Exception {
        CheckMojo mojo = mojo(gate("NONE", null, 20, null, null, null, null));
        mojo.maxWarnings = 3;

        mojo.applyConfigGate(root);

        assertEquals(3, mojo.maxWarnings);
    }

    @Test
    void committedFormatsAndOutputSeedTheUnsetParameters() throws Exception {
        CheckMojo mojo = mojo(gate(null, null, null, null, null,
                List.of("SARIF", "JSON"), "build/analyser"));

        mojo.applyConfigGate(root);

        assertEquals("SARIF,JSON", mojo.formats);
        assertEquals(root.resolve("build/analyser").toFile(), mojo.outputFile);
    }

    @Test
    void aGateThatCarriesNoInstructionChangesNothing() throws Exception {
        CheckMojo mojo = mojo(new AnalyserConfig.Gate(null, null, null, null, null, null, null));

        mojo.applyConfigGate(root);

        assertNull(mojo.failOn);
        assertNull(mojo.maxWarnings);
        assertNull(mojo.minCoverage);
        assertNull(mojo.maxDuplication);
        assertNull(mojo.formats);
        assertNull(mojo.outputFile);
    }

    @Test
    void anInvalidCommittedFailOnFailsTheBuildWithTheValueAndTheFile() {
        CheckMojo mojo = mojo(gate("BOGUS", null, null, null, null, null, null));

        MojoExecutionException thrown = assertThrows(MojoExecutionException.class,
                () -> mojo.applyConfigGate(root));

        assertTrue(thrown.getMessage().contains(".aem-analyser.yml"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("BOGUS"), thrown.getMessage());
    }

    @Test
    void anInvalidCommittedMaxWarningsFailsTheBuild() {
        CheckMojo mojo = mojo(gate(null, null, -1, null, null, null, null));

        assertThrows(MojoExecutionException.class, () -> mojo.applyConfigGate(root));
    }

    private CheckMojo mojo(AnalyserConfig.Gate gate) {
        CheckMojo mojo = new CheckMojo();
        mojo.activeConfig = new AnalyserConfig(1, Map.of(),
                new AnalyserConfig.Allowlists(Set.of(), Set.of()), gate);
        return mojo;
    }

    private static AnalyserConfig.Gate gate(String failOn, Boolean failOnWarning, Integer maxWarnings,
                                            Double minCoverage, Double maxDuplication,
                                            List<String> formats, String output) {
        return new AnalyserConfig.Gate(failOn, failOnWarning, maxWarnings, minCoverage, maxDuplication,
                formats, output);
    }

    private static Violation violation(Severity severity) {
        return new Violation("AEM-DUP-001", severity, "DUPLICATE_SERVLET_PATH", "duplicate path",
                "core/src/A.java", TextRegion.forWholeFile(), null, null, List.of());
    }
}
