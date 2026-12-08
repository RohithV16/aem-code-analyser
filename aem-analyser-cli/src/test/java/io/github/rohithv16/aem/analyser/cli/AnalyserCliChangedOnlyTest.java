package io.github.rohithv16.aem.analyser.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code --changed-only} must report the same findings a full scan reports for the files it covers.
 *
 * <p>Two ways it did not: the parse set was narrowed to the changed files (so a changed template
 * that references an unchanged class was reported as referencing a class that does not exist), and
 * the line filter required a file-level finding to sit on line 1 — an orphaned OSGi configuration
 * changed further down the file disappeared from every scoped run.
 */
class AnalyserCliChangedOnlyTest {

    private static final String CONFIG =
            "ui.config/src/main/content/jcr_root/apps/example/osgiconfig/config/com.example.nobody.pid.cfg.json";

    private static void writeConfigModule(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>scope-cli-fixture</artifactId>
                  <version>1.0.0-SNAPSHOT</version>
                  <packaging>pom</packaging>
                  <modules><module>ui.config</module></modules>
                </project>
                """);
        Path module = Files.createDirectories(project.resolve("ui.config"));
        Files.writeString(module.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>com.example</groupId>
                    <artifactId>scope-cli-fixture</artifactId>
                    <version>1.0.0-SNAPSHOT</version>
                  </parent>
                  <artifactId>scope-cli-fixture-ui.config</artifactId>
                  <packaging>content-package</packaging>
                </project>
                """);
    }

    @Test
    void aFileLevelFindingSurvivesLineScoping(@TempDir Path project) throws Exception {
        writeConfigModule(project);
        Path config = project.resolve(CONFIG);
        Files.createDirectories(config.getParent());
        String initial = """
                {
                  "enabled": true,
                  "debug": false
                }
                """;
        Files.writeString(config, initial);

        git(project, "init", "-q");
        git(project, "config", "user.email", "test@example.com");
        git(project, "config", "user.name", "Test");
        git(project, "add", "-A");
        git(project, "commit", "-qm", "baseline");

        // Change a line BELOW line 1: the finding itself is file-level, not line-level.
        Files.writeString(config, initial.replace("\"debug\": false", "\"debug\": true"));

        CliTestSupport.Run full = CliTestSupport.run(project, "--no-html", "--no-sonar", "--no-cache");
        assertTrue(full.output().contains("AEM-DEAD-001"),
                () -> "fixture must produce the orphaned-configuration finding:\n" + full.output());

        CliTestSupport.Run scoped = CliTestSupport.run(project,
                "--no-html", "--no-sonar", "--no-cache", "--changed-only");
        assertTrue(scoped.output().contains("AEM-DEAD-001"),
                () -> "a file-level finding in a changed file must survive line scoping:\n"
                        + scoped.output() + "\n--- stderr ---\n" + scoped.errors());
        assertEquals(full.exitCode(), scoped.exitCode(),
                () -> "the scoped run must reach the same verdict for the changed file:\n"
                        + scoped.output() + "\n--- stderr ---\n" + scoped.errors());
    }

    @Test
    void aScopedRunSaysWhatItWithheld(@TempDir Path project) throws Exception {
        writeConfigModule(project);
        Path config = project.resolve(CONFIG);
        Files.createDirectories(config.getParent());
        Files.writeString(config, "{\n  \"enabled\": true\n}\n");

        git(project, "init", "-q");
        git(project, "config", "user.email", "test@example.com");
        git(project, "config", "user.name", "Test");
        git(project, "add", "-A");
        git(project, "commit", "-qm", "baseline");

        Path readme = Files.createDirectories(project.resolve("docs")).resolve("notes.md");
        Files.writeString(readme, "unrelated change\n");

        CliTestSupport.Run scoped = CliTestSupport.run(project,
                "--no-html", "--no-sonar", "--no-cache", "--changed-only");

        assertTrue(scoped.errors().contains("withheld by --changed-only"),
                () -> "a scoped run must not look clean without saying what it hid:\n" + scoped.errors());
    }

    private static void git(Path dir, String... args) throws Exception {
        var command = new java.util.ArrayList<String>();
        command.add("git");
        command.addAll(java.util.List.of(args));
        Process process = new ProcessBuilder(command).directory(dir.toFile())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        int exit = process.waitFor();
        if (exit != 0) {
            throw new IllegalStateException("git " + String.join(" ", args) + " failed: " + output);
        }
    }
}
