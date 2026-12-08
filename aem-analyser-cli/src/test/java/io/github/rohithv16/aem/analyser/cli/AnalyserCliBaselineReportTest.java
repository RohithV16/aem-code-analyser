package io.github.rohithv16.aem.analyser.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #126: {@code --baseline-report} lists accepted findings at INFO so renderers without
 * suppression support can still show them. The copy must keep the finding's identity — the JSON
 * document's {@code fingerprint} has to be the value the baseline entry and SARIF use for the same
 * finding, or a dashboard watching a baseline being paid down sees it removed and re-added.
 */
class AnalyserCliBaselineReportTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void acceptedFindingKeepsOneFingerprintAcrossBaselineJsonAndSarif(@TempDir Path project)
            throws Exception {
        CliTestSupport.writeSchedulerProject(project);

        CliTestSupport.Run baselineRun = CliTestSupport.run(project, "--no-html", "--no-sonar",
                "--no-color", "--no-cache", "--update-baseline");
        assertEquals(0, baselineRun.exitCode(), baselineRun.output());

        JsonNode baseline = mapper.readTree(
                Files.readString(project.resolve(".aem-analyser-baseline.json")));
        String baselineFingerprint = baseline.at("/entries/0/fingerprint").asText();

        Path out = project.resolve("out");
        CliTestSupport.Run reportRun = CliTestSupport.run(project, "--no-html", "--no-sonar",
                "--no-color", "--no-cache", "--baseline-report", "-f", "JSON,SARIF,TEXT",
                "-o", out.toString());
        assertEquals(0, reportRun.exitCode(), reportRun.output());

        JsonNode json = mapper.readTree(Files.readString(out.resolve("aem-analyser-report.json")))
                .at("/violations/0");
        JsonNode sarif = mapper.readTree(Files.readString(out.resolve("aem-analyser.sarif")))
                .at("/runs/0/results/0");

        assertEquals("INFO", json.get("severity").asText(), reportRun.output());
        assertEquals(baselineFingerprint, json.get("fingerprint").asText(),
                "the JSON identity must match the baseline entry it came from");
        assertEquals(baselineFingerprint,
                sarif.at("/partialFingerprints/aemAnalyserFingerprint~1v1").asText(),
                "JSON and SARIF must agree about the same finding");
        assertEquals("accepted", sarif.at("/suppressions/0/status").asText());
        assertTrue(reportRun.output().contains("[baseline]"),
                "the human console keeps the marker: " + reportRun.output());
    }
}
