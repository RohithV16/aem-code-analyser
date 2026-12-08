package io.github.rohithv16.aem.analyser.gradle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;

import io.github.rohithv16.aem.analyser.core.api.AnalysisContext;
import io.github.rohithv16.aem.analyser.core.api.DefaultAemCodeAnalyser;
import io.github.rohithv16.aem.analyser.core.baseline.BaselineStore;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #111: {@code aemAnalyserCheck} applies the committed {@code .aem-analyser-baseline.json}.
 *
 * <p>Before this the task gated on the raw findings, so a project that had baselined its legacy debt
 * in the CLI (or in {@code mvn verify}) could not get a green Gradle build. These tests write a real
 * baseline from the core API — the same fingerprints the other entry points store — and then drive
 * the task, so the proof covers the actual file format rather than a hand-made stub.
 */
class AemAnalyserBaselineTest extends AbstractGradlePluginTest {

    /** One mandatory {@code @Reference} to a service nothing registers: AEM-QUAL-008, severity ERROR. */
    private static final String PROBE = """
            package com.example;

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

    private void projectWithUnprovidedReference(String buildScript) throws IOException {
        write("settings.gradle.kts", "rootProject.name = \"baselined\"\n");
        write("build.gradle.kts", buildScript);
        write("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>baselined</artifactId>
                  <version>1.0.0</version>
                  <packaging>jar</packaging>
                </project>
                """);
        write("src/main/java/com/example/UnprovidedReferenceProbe.java", PROBE);
    }

    private static final String BUILD = """
            plugins {
                id("io.github.rohithv16.aem-analyser")
            }

            aemAnalyser {
                enableSonar = false
            }
            """;

    @Test
    void theCommittedBaselineTurnsAnAcceptedFindingIntoAPass() throws Exception {
        projectWithUnprovidedReference(BUILD);
        // Without a baseline the very same tree fails the default gate: that is the control.
        BuildResult control = runAndFail("aemAnalyserCheck");
        assertTrue(control.getOutput().contains("1 finding(s) at or above ERROR"),
                () -> "the fixture must fail before it is baselined: " + control.getOutput());

        acceptCurrentFindings(projectDir.resolve(".aem-analyser-baseline.json"));

        BuildResult result = run("aemAnalyserCheck");

        assertTrue(result.getOutput().contains("0 findings (0 error, 0 warning, 0 info)"),
                () -> "the committed baseline must suppress the accepted finding: " + result.getOutput());
        assertTrue(result.getOutput().contains("baseline suppressed"),
                () -> "the run must say the baseline applied: " + result.getOutput());
        assertTrue(run("aemAnalyserCheck").getOutput().contains("Task :aemAnalyserCheck UP-TO-DATE"),
                "an unchanged tree and baseline must be up to date");
    }

    @Test
    void deletingTheBaselineReRunsTheTaskInsteadOfReplayingACachedPass() throws Exception {
        projectWithUnprovidedReference(BUILD);
        Path baseline = projectDir.resolve(".aem-analyser-baseline.json");
        acceptCurrentFindings(baseline);
        run("aemAnalyserCheck");

        Files.delete(baseline);

        BuildResult result = runAndFail("aemAnalyserCheck");
        assertFalse(result.getOutput().contains("Task :aemAnalyserCheck UP-TO-DATE"),
                () -> "the baseline is a declared input, so removing it must re-run the analysis: "
                        + result.getOutput());
        assertTrue(result.getOutput().contains("1 finding(s) at or above ERROR"),
                () -> "the finding must be un-accepted once the baseline is gone: " + result.getOutput());
    }

    @Test
    void anExplicitlyConfiguredBaselineIsUsed() throws Exception {
        projectWithUnprovidedReference("""
                plugins {
                    id("io.github.rohithv16.aem-analyser")
                }

                aemAnalyser {
                    enableSonar = false
                    baseline = file("accepted/legacy.json")
                }
                """);
        acceptCurrentFindings(projectDir.resolve("accepted/legacy.json"));

        BuildResult result = run("aemAnalyserCheck");

        assertTrue(result.getOutput().contains("0 findings (0 error, 0 warning, 0 info)"),
                () -> "aemAnalyser { baseline = ... } must be honoured: " + result.getOutput());
    }

    /** Writes the accepted set the way {@code --update-baseline} would, from the real analysis. */
    private void acceptCurrentFindings(Path baseline) throws Exception {
        AnalysisReport report = new DefaultAemCodeAnalyser()
                .analyze(AnalysisContext.builder(projectDir).enableSonar(false).build());
        Files.createDirectories(baseline.getParent());
        BaselineStore.save(baseline, report);
    }
}
