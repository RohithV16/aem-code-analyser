package io.github.rohithv16.aem.analyser.gradle;

import java.io.IOException;
import java.nio.file.Files;

import org.gradle.testkit.runner.BuildResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A Gradle AEM project is not a Maven project, and the analyser must not demand a {@code pom.xml}
 * it will never have. The analysis reads sources, so the task only needs the module graph.
 */
class AemAnalyserPomlessProjectTest extends AbstractGradlePluginTest {

    @Test
    void analysesAProjectWithoutARootPom() throws IOException {
        write("settings.gradle.kts", """
                rootProject.name = "gradle-only"
                include(":ui.apps")
                """);
        write("build.gradle.kts", """
                plugins {
                    id("io.github.rohithv16.aem-analyser")
                }

                aemAnalyser {
                    failOn = "NONE"
                    enableSonar = false
                }
                """);
        write("ui.apps/build.gradle.kts", "\n");
        write("ui.apps/src/main/java/com/example/App.java", """
                package com.example;
                public class App {
                }
                """);

        BuildResult result = run("aemAnalyserCheck");

        assertTrue(result.getOutput().contains("AEM Code Analyser: "),
                () -> "the task must run an analysis, not fail on discovery: " + result.getOutput());
        assertTrue(Files.isRegularFile(projectDir.resolve("build/aem-analyser/aem-analyser.sarif")),
                "the SARIF report must be written");
        assertTrue(Files.isRegularFile(projectDir.resolve("build/aem-analyser/aem-analyser.txt")),
                "the text report must be written");
    }

    @Test
    void namesBothDiscoveryCandidatesWhenNeitherExists() throws IOException {
        write("settings.gradle.kts", "");
        write("build.gradle.kts", """
                plugins {
                    id("io.github.rohithv16.aem-analyser")
                }
                aemAnalyser { failOn = "NONE"; enableSonar = false }
                """);

        // An empty settings file is still a settings file: delete it to model a folder that has
        // neither descriptor.
        Files.delete(projectDir.resolve("settings.gradle.kts"));

        BuildResult result = runAndFail("aemAnalyserCheck");

        assertTrue(result.getOutput().contains("No root pom.xml"),
                () -> "the failure must name pom.xml: " + result.getOutput());
        assertTrue(result.getOutput().contains("settings.gradle.kts"),
                () -> "the failure must name the Gradle alternative: " + result.getOutput());
    }
}
