package io.github.rohithv16.aem.analyser.maven;

import io.github.rohithv16.aem.analyser.core.baseline.BaselineStore;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #112: the {@code mvn site} page must show the findings the gate sees.
 *
 * <p>{@code aem-analyser:check} and {@code aem-analyser:report} apply the committed rule overrides
 * and the baseline; the site report used to render the raw analysis, so a team that muted a rule
 * still published a page listing it. These tests run the real analysis over a temporary project, so
 * the assertion is about the report the page is built from, not a mock.
 */
class SiteReportConfigTest {

    /** One class with a mandatory {@code @Reference} to a service nothing registers: AEM-QUAL-008. */
    private static final String PROBE = """
            package com.probe;

            import org.osgi.service.component.annotations.Component;
            import org.osgi.service.component.annotations.Reference;

            interface UnprovidedService {
                String name();
            }

            @Component(service = UnprovidedReferenceProbe.class)
            class UnprovidedReferenceProbe {

                @Reference
                private UnprovidedService unprovidedService;

                public String go() {
                    return unprovidedService.name();
                }
            }
            """;

    @TempDir
    Path root;

    @Test
    void aRuleDisabledInTheCommittedConfigIsNotOnThePage() throws IOException {
        writeProbe();
        write(".aem-analyser.yml", """
                schemaVersion: 1
                rules:
                  AEM-QUAL-008:
                    enabled: false
                """);

        AnalysisReport report = siteReport().analysis();

        assertTrue(report.violations().stream().noneMatch(v -> "AEM-QUAL-008".equals(v.ruleId())),
                () -> "a muted rule must not survive into the site report: " + report.violations());
        // The page's rule table is built from ruleCounts(), so this is the exact data `mvn site`
        // renders — asserting the report alone would leave the sink path uncovered.
        assertTrue(AemAnalyserSiteReport.ruleCounts(report).stream()
                        .noneMatch(rule -> "AEM-QUAL-008".equals(rule.ruleId())),
                () -> "the site page would still list the muted rule: " + report.violations());
    }

    @Test
    void withoutTheConfigTheSameRuleIsReported() throws IOException {
        writeProbe();

        AnalysisReport report = siteReport().analysis();

        assertTrue(report.violations().stream().anyMatch(v -> "AEM-QUAL-008".equals(v.ruleId())),
                () -> "the fixture must raise AEM-QUAL-008 when nothing mutes it: " + report.violations());
    }

    @Test
    void anAcceptedFindingIsSuppressedAndTheBaselineIsNotRewritten() throws IOException {
        writeProbe();
        // Accept the current finding the way `--update-baseline` would, from the real analysis.
        AnalysisReport raw = siteReport().analysis();
        Path baseline = root.resolve(".aem-analyser-baseline.json");
        BaselineStore.save(baseline, raw);
        byte[] before = Files.readAllBytes(baseline);

        AnalysisReport report = siteReport().analysis();

        assertEquals(0, report.violations().size(),
                () -> "a baselined finding must not appear on the page: " + report.violations());
        assertFalse(report.acceptedViolations().isEmpty(),
                "the accepted finding should still be known to the report, not simply dropped");
        assertEquals(new String(before), new String(Files.readAllBytes(baseline)),
                "generating documentation must not rewrite the project's baseline");
    }

    private AemAnalyserSiteReport siteReport() {
        AemAnalyserSiteReport mojo = new AemAnalyserSiteReport();
        mojo.projectRoot = root.toFile();
        return mojo;
    }

    private void writeProbe() throws IOException {
        // A bare pom makes this a project root: without one the analyser has no reactor to scope to.
        write("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.probe</groupId>
                  <artifactId>probe</artifactId>
                  <version>1.0.0</version>
                  <packaging>jar</packaging>
                </project>
                """);
        write("src/main/java/com/probe/UnprovidedReferenceProbe.java", PROBE);
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
