package io.github.rohithv16.aem.analyser.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code -o} takes a directory or a file. Naming a file must not create a directory that holds the
 * report under a default name: a pipeline that then reads the named path finds a folder.
 */
class AnalyserCliOutputPathTest {

    @Test
    void explicitSarifPathIsWrittenAsAFile(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path report = project.resolve("out/aem.sarif");

        CliTestSupport.Run run = CliTestSupport.run(project,
                "-f", "SARIF", "-o", report.toString(), "--no-html", "--no-sonar");

        assertEquals(0, run.exitCode(), run.output());
        assertTrue(Files.isRegularFile(report), "expected a SARIF file at " + report);
        assertFalse(Files.isDirectory(report), "-o with a file extension must not create a directory");
    }

    /** --help promises the extension selects the format; an -o file must never be silently dropped. */
    @Test
    void fileExtensionSelectsTheFormatWithoutAnExplicitFormat(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path report = project.resolve("out/aem.sarif");

        CliTestSupport.Run run = CliTestSupport.run(project, "-o", report.toString(), "--no-sonar");

        assertEquals(0, run.exitCode(), run.output());
        assertTrue(Files.isRegularFile(report), "the requested SARIF file must exist: " + run.errors());

        Path json = project.resolve("out2/report.json");
        CliTestSupport.Run jsonRun = CliTestSupport.run(project, "-o", json.toString(),
                "--no-html", "--no-sonar");
        assertEquals(0, jsonRun.exitCode(), jsonRun.output());
        assertTrue(Files.isRegularFile(json), "a .json -o writes the JSON report: " + jsonRun.errors());
    }

    /** The extension adds a format; it never replaces the formats the user asked for. */
    @Test
    void extensionFormatIsAddedNotSubstituted(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path report = project.resolve("out/aem.sarif");

        CliTestSupport.Run run = CliTestSupport.run(project, "-f", "JSON",
                "-o", report.toString(), "--no-html", "--no-sonar");

        assertEquals(0, run.exitCode(), run.output());
        assertTrue(Files.isRegularFile(report), "the extension selects SARIF: " + run.errors());
        assertTrue(Files.isRegularFile(project.resolve("out/aem-analyser-report.json")),
                "the explicitly requested JSON report still runs: " + run.errors());
    }

    @Test
    void outputDirectoryStillReceivesTheDefaultFileName(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path directory = project.resolve("out");

        CliTestSupport.Run run = CliTestSupport.run(project,
                "-f", "SARIF", "-o", directory.toString(), "--no-html", "--no-sonar");

        assertEquals(0, run.exitCode(), run.output());
        assertTrue(Files.isRegularFile(directory.resolve("aem-analyser.sarif")),
                "a directory-style -o keeps the default file name");
    }

    /** A file path naming one format must not swallow the other reports of a multi-format run. */
    @Test
    void fileOutputPathDoesNotCollideWithOtherFormats(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path report = project.resolve("out/report.sarif");

        CliTestSupport.Run run = CliTestSupport.run(project,
                "-f", "SARIF,HTML", "-o", report.toString(), "--no-sonar");

        assertEquals(0, run.exitCode(), run.output());
        assertTrue(Files.isRegularFile(report), "SARIF must land in the named file");
        assertTrue(Files.isRegularFile(project.resolve("out/aem-analyser-report.html")),
                "the dashboard must go to the parent directory, not overwrite the SARIF file");
    }

    @Test
    void nestedDirectoryIsCreated(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path directory = project.resolve("build/reports/aem");

        CliTestSupport.Run run = CliTestSupport.run(project,
                "-f", "SONAR", "-o", directory.toString(), "--no-html", "--no-sonar");

        assertEquals(0, run.exitCode(), run.output());
        assertTrue(Files.isRegularFile(directory.resolve("sonar-aem-analyser-report.json")),
                "missing parent directories must be created");
    }

    /**
     * Issue #135: JSON, SONAR and GITLAB all end in {@code .json}, so {@code -o aem.json} used to be
     * handed to each of them in turn and the last exporter silently replaced the earlier report.
     */
    @Test
    void oneJsonPathForTwoJsonFormatsIsAUsageError(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path report = project.resolve("out/aem.json");

        CliTestSupport.Run run = CliTestSupport.run(project,
                "-f", "JSON,SONAR", "-o", report.toString(), "--no-html", "--no-sonar");

        assertEquals(2, run.exitCode(), run.output() + run.errors());
        // The message quotes the path as given, so it carries the platform separator: normalise
        // before asserting, or windows-latest fails on '\\out\\aem.json'.
        String message = (run.output() + run.errors()).replace('\\', '/');
        assertTrue(message.contains("out/aem.json"), message);
        assertTrue(message.contains("JSON") && message.contains("SONAR"), message);
        assertTrue(message.contains("aem-analyser-report.json")
                        && message.contains("sonar-aem-analyser-report.json"),
                "the error must name the canonical files that can disambiguate: " + message);
        assertFalse(Files.exists(report), "an ambiguous run must not write one format over the other");
    }

    @Test
    void jsonAndGitlabShareOneJsonPathIsAUsageError(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path report = project.resolve("out/aem.json");

        CliTestSupport.Run run = CliTestSupport.run(project,
                "-f", "JSON,GITLAB", "-o", report.toString(), "--no-html", "--no-sonar");

        assertEquals(2, run.exitCode(), run.output() + run.errors());
        assertTrue((run.output() + run.errors()).contains("gitlab-code-quality.json"), run.errors());
        assertFalse(Files.exists(report));
    }

    @Test
    void anUnambiguousJsonNameGivesThatFormatTheFileAndTheOthersTheParent(@TempDir Path project)
            throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path report = project.resolve("out/sonar-aem-analyser-report.json");

        CliTestSupport.Run run = CliTestSupport.run(project,
                "-f", "JSON,SONAR", "-o", report.toString(), "--no-html", "--no-sonar");

        assertEquals(0, run.exitCode(), run.output() + run.errors());
        assertTrue(Files.isRegularFile(report), "SONAR writes the canonically named file");
        assertTrue(Files.isRegularFile(project.resolve("out/aem-analyser-report.json")),
                "JSON goes to the parent under its own name, not into the Sonar document");
        String sonar = Files.readString(report);
        assertTrue(sonar.contains("\"issues\""), sonar);
        assertTrue(Files.readString(project.resolve("out/aem-analyser-report.json"))
                .contains("\"violations\""), "the JSON report must survive the multi-format run");
    }

    @Test
    void aSingleJsonFormatStillWritesTheNamedFile(@TempDir Path project) throws Exception {
        CliTestSupport.writeMinimalProject(project);
        Path report = project.resolve("out/aem.json");

        CliTestSupport.Run run = CliTestSupport.run(project,
                "-f", "JSON", "-o", report.toString(), "--no-html", "--no-sonar");

        assertEquals(0, run.exitCode(), run.output() + run.errors());
        assertTrue(Files.isRegularFile(report), "one format cannot be ambiguous");
        assertTrue(Files.readString(report).contains("\"violations\""), "JSON must land in the file");
    }
}
