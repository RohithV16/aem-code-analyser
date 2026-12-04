package io.github.rohithv16.aem.analyser.gradle;

import java.io.IOException;

import org.gradle.testkit.runner.BuildResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The plugin must be applicable to every project shape an AEM build has, including the ones that
 * never create a {@code check} task.
 */
class AemAnalyserPluginApplicationTest extends AbstractGradlePluginTest {

    @Test
    void appliesToAProjectWithNoCheckTask() throws IOException {
        write("settings.gradle.kts", "rootProject.name = \"content-only\"\n");
        write("build.gradle.kts", "plugins { id(\"io.github.rohithv16.aem-analyser\") }\n");

        BuildResult result = run("tasks", "--all");

        assertTrue(result.getOutput().contains("aemAnalyserCheck"),
                () -> "the task must exist even without `check`: " + result.getOutput());
        assertEquals(org.gradle.testkit.runner.TaskOutcome.SUCCESS, result.task(":tasks").getOutcome());
    }

    @Test
    void checkDependsOnTheAnalyserWhenBaseIsApplied() throws IOException {
        write("settings.gradle.kts", "rootProject.name = \"java-project\"\n");
        write("build.gradle.kts", """
                plugins {
                    java
                    id("io.github.rohithv16.aem-analyser")
                }
                """);

        BuildResult result = run("check", "--dry-run");

        assertTrue(result.getOutput().contains(":aemAnalyserCheck SKIPPED"),
                () -> "`check` must depend on aemAnalyserCheck: " + result.getOutput());
    }
}
