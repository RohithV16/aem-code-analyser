package io.github.rohithv16.aem.analyser.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code --timeout} is documented as a budget for the whole analysis. It used to guard only the Java
 * parse loop, so a run whose rule/duplication phases took 60&times; the budget still printed
 * {@code GATE PASSED} and exited 0 — a truncated scan indistinguishable from a complete one (#136).
 *
 * <p>The fixture is deliberately more than a second of work so the assertion holds on a fast machine:
 * a budget that expires must stop the run as <em>incomplete</em>, never as a verdict.</p>
 */
class AnalyserCliTimeoutTest {

    @Test
    void anExpiredBudgetExitsTwoWithoutAGateVerdict(@TempDir Path project) throws Exception {
        writeSlowProject(project);

        CliTestSupport.Run run = CliTestSupport.run(project, "--no-html", "--no-sonar", "--no-cache",
                "--timeout", "1");

        assertEquals(2, run.exitCode(), run.output() + "\n---\n" + run.errors());
        assertTrue(run.errors().contains("did not complete"), run.errors());
        assertTrue(run.errors().contains("--timeout"), run.errors());
        assertTrue(run.errors().contains("expired during"), run.errors());
        assertFalse(run.output().contains("GATE PASSED"),
                "a truncated scan must never print a passing verdict:\n" + run.output());
        assertFalse(run.output().contains("GATE FAILED"),
                "a truncated scan must never print a failing verdict either:\n" + run.output());
    }

    @Test
    void aBudgetThatFitsStillProducesTheNormalVerdict(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);

        CliTestSupport.Run run = CliTestSupport.run(project, "--no-html", "--no-sonar",
                "--timeout", "600");

        assertEquals(0, run.exitCode(), run.output() + run.errors());
        assertTrue(run.output().contains("GATE PASSED"), run.output());
    }

    /** One class with enough methods that the rule and duplication phases outlast a 1 s budget. */
    private static void writeSlowProject(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><artifactId>fixture</artifactId>"
                        + "<packaging>pom</packaging></project>");
        Path source = Files.createDirectories(project.resolve("src/main/java/example"));
        StringBuilder java = new StringBuilder("package example;\npublic class Huge {\n");
        for (int i = 0; i < 800; i++) {
            java.append("    int method").append(i)
                    .append("(int a, int b) { int x = a + ").append(i)
                    .append("; if (x > b) { x = x * 2; } return x + b; }\n");
        }
        java.append("}\n");
        Files.writeString(source.resolve("Huge.java"), java.toString());
    }
}
