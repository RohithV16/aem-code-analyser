package io.github.rohithv16.aem.analyser.gradle;

import java.io.IOException;

import org.gradle.testkit.runner.BuildResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The committed config is the file a team mutes rules in, so Gradle must read the same one the CLI
 * and the Maven mojo read. These tests use the two-servlet fixture that yields exactly one error
 * (AEM-DUP-001) and two warnings (AEM-QUAL-001), so a waiver is visible in the finding count.
 */
class AemAnalyserConfigTest extends AbstractGradlePluginTest {

    private void projectWithDuplicateServlets() throws IOException {
        write("settings.gradle.kts", """
                rootProject.name = "configured"
                include(":content")
                """);
        write("build.gradle.kts", """
                plugins {
                    id("io.github.rohithv16.aem-analyser")
                }

                aemAnalyser {
                    // failOn is deliberately left at its convention: the committed gate decides.
                    enableSonar = false
                }
                """);
        write("content/build.gradle.kts", "\n");
        write("content/src/main/java/com/example/AlphaServlet.java", """
                package com.example;

                import javax.servlet.Servlet;
                import org.apache.sling.api.servlets.SlingSafeMethodsServlet;
                import org.osgi.service.component.annotations.Component;

                @Component(
                        service = Servlet.class,
                        property = {
                                "sling.servlet.paths=/bin/fixture/duplicate",
                                "sling.servlet.methods=GET"
                        })
                public class AlphaServlet extends SlingSafeMethodsServlet {
                }
                """);
        write("content/src/main/java/com/example/BetaServlet.java", """
                package com.example;

                import javax.servlet.Servlet;
                import org.apache.sling.api.servlets.SlingSafeMethodsServlet;
                import org.osgi.service.component.annotations.Component;

                @Component(
                        service = Servlet.class,
                        property = {
                                "sling.servlet.paths=/bin/fixture/duplicate",
                                "sling.servlet.methods=GET"
                        })
                public class BetaServlet extends SlingSafeMethodsServlet {
                }
                """);
    }

    private static final String DISABLED_RULES = """
            schemaVersion: 1
            rules:
              AEM-DUP-001:
                enabled: false
              AEM-QUAL-001:
                enabled: false
            gate:
              failOn: NONE
            """;

    @Test
    void committedGateReplacesTheConvention() throws IOException {
        projectWithDuplicateServlets();
        write(".aem-analyser.yml", """
                schemaVersion: 1
                gate:
                  failOn: NONE
                """);

        BuildResult result = run("aemAnalyserCheck");

        assertTrue(result.getOutput().contains("3 findings (1 error, 2 warning, 0 info)"),
                () -> "the analysis must still see the findings: " + result.getOutput());
    }

    @Test
    void disabledRulesAreHonouredAndTheConfigIsAnInput() throws IOException {
        projectWithDuplicateServlets();
        write(".aem-analyser.yml", DISABLED_RULES);

        BuildResult result = run("aemAnalyserCheck");

        assertTrue(result.getOutput().contains("0 findings (0 error, 0 warning, 0 info)"),
                () -> "disabled rules must not be reported: " + result.getOutput());

        BuildResult second = run("aemAnalyserCheck");
        assertTrue(second.getOutput().contains("Task :aemAnalyserCheck UP-TO-DATE"),
                () -> "an unchanged tree and config must be up to date: " + second.getOutput());

        write(".aem-analyser.yml", DISABLED_RULES.replace("failOn: NONE", "failOn: WARNING"));
        BuildResult third = run("aemAnalyserCheck");
        assertFalse(third.getOutput().contains("Task :aemAnalyserCheck UP-TO-DATE"),
                () -> "editing the waiver must re-run the analysis: " + third.getOutput());
    }

    @Test
    void anExplicitExtensionGateWinsOverTheCommittedDefault() throws IOException {
        projectWithDuplicateServlets();
        write(".aem-analyser.yml", """
                schemaVersion: 1
                gate:
                  failOn: NONE
                """);
        write("build.gradle.kts", """
                plugins {
                    id("io.github.rohithv16.aem-analyser")
                }

                aemAnalyser {
                    failOn = "ERROR"
                    enableSonar = false
                }
                """);

        BuildResult result = runAndFail("aemAnalyserCheck");

        assertTrue(result.getOutput().contains("1 finding(s) at or above ERROR"),
                () -> "an explicit extension value must beat the committed default: " + result.getOutput());
    }
}
