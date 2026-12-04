package io.github.rohithv16.aem.analyser.gradle;

import java.io.IOException;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the cache contract in the only build shape a real AEM project has: more than one module.
 *
 * <p>Compiling a subproject writes only under its own {@code build/}, so a task whose inputs are
 * the project tree must ignore it. The last assertion is the other half of the contract: a source
 * edit inside the subproject must still invalidate the task, so this cannot be satisfied by
 * excluding the module altogether.
 */
class AemAnalyserCachingTest extends AbstractGradlePluginTest {

    private void multiModuleBuild() throws IOException {
        write("settings.gradle.kts", """
                rootProject.name = "multi-module"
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
        write("ui.apps/build.gradle.kts", "plugins { java }\n");
        write("ui.apps/src/main/java/com/example/App.java", """
                package com.example;
                public class App {
                }
                """);
    }

    @Test
    void compilingASubprojectDoesNotInvalidateTheAnalysis() throws IOException {
        multiModuleBuild();
        run("aemAnalyserCheck");

        BuildResult compiled = run(":ui.apps:jar");
        assertEquals(TaskOutcome.SUCCESS, compiled.task(":ui.apps:jar").getOutcome(),
                () -> "the subproject must actually compile: " + compiled.getOutput());

        BuildResult second = run("aemAnalyserCheck");
        assertTrue(second.getOutput().contains("Task :aemAnalyserCheck UP-TO-DATE"),
                () -> "ui.apps/build/ must not be an input: " + second.getOutput());
    }

    @Test
    void editingASubprojectSourceStillInvalidatesTheAnalysis() throws IOException {
        multiModuleBuild();
        run("aemAnalyserCheck");

        write("ui.apps/src/main/java/com/example/App.java", """
                package com.example;
                public class App {
                    public String greeting() {
                        return "hello";
                    }
                }
                """);

        BuildResult second = run("aemAnalyserCheck");
        assertFalse(second.getOutput().contains("Task :aemAnalyserCheck UP-TO-DATE"),
                () -> "a source edit must re-run the analysis: " + second.getOutput());
    }
}
