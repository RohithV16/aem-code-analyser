package io.github.rohithv16.aem.analyser.core.export;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.rohithv16.aem.analyser.core.baseline.Baseline;
import io.github.rohithv16.aem.analyser.core.baseline.BaselineEntry;
import io.github.rohithv16.aem.analyser.core.baseline.BaselineFilter;
import io.github.rohithv16.aem.analyser.core.baseline.Fingerprint;
import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import io.github.rohithv16.aem.analyser.core.model.report.Severity;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import org.junit.jupiter.api.Test;

import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #116: two findings that share a rule, file and message are still two findings. A baseline
 * treats them as a multiset, but GitLab keys a code-quality issue by {@code fingerprint} and SARIF
 * uses {@code partialFingerprints} as the alert identity, so a shared value makes one of them
 * disappear from the review surface while the gate keeps failing on it. All three consumer formats
 * must publish one unique value per occurrence, and the same value for the same finding.
 */
class FindingIdentityExportTest {

    private final ObjectMapper mapper = new ObjectMapper();

    /** Two empty methods: same rule, same file, same message, different lines. */
    private static Violation emptyMethod(int line) {
        return new Violation("java:S1186", Severity.WARNING, null,
                "Add a nested comment explaining why this method is empty, throw an "
                        + "UnsupportedOperationException or complete the implementation.",
                "core/src/main/java/com/acme/TwoHooks.java", new TextRegion(line, 16, line, 19),
                null, null, List.of());
    }

    private static AnalysisReport twoEmptyMethods() {
        return new AnalysisReport(Path.of("/mock"), Map.of(),
                List.of(emptyMethod(5), emptyMethod(8)), 1);
    }

    private static String export(ReportExporter exporter, AnalysisReport report) throws Exception {
        StringWriter writer = new StringWriter();
        exporter.export(report, writer);
        return writer.toString();
    }

    @Test
    void jsonGitlabAndSarifPublishTheSameDistinctIdentityPerOccurrence() throws Exception {
        AnalysisReport report = twoEmptyMethods();
        String base = Fingerprint.of(report.violations().get(0));
        assertEquals(base, Fingerprint.of(report.violations().get(1)),
                "both findings share the baseline identity; that is what the multiset baseline uses");

        List<String> json = new ArrayList<>();
        for (JsonNode entry : mapper.readTree(export(new JsonReportExporter(), report)).get("violations")) {
            json.add(entry.get("fingerprint").asText());
        }
        List<String> gitlab = new ArrayList<>();
        for (JsonNode issue : mapper.readTree(export(new GitLabCodeQualityExporter(), report))) {
            gitlab.add(issue.get("fingerprint").asText());
        }
        List<String> sarif = new ArrayList<>();
        for (JsonNode result : mapper.readTree(export(new SarifReportExporter(), report))
                .at("/runs/0/results")) {
            sarif.add(result.at("/partialFingerprints/aemAnalyserFingerprint~1v1").asText());
        }

        assertEquals(List.of(base, base + ":2"), json,
                "the first occurrence keeps the baseline value, the second is suffixed");
        assertEquals(json, gitlab, "GitLab must publish the same identities as the JSON report");
        assertEquals(json, sarif, "SARIF must publish the same identities as the JSON report");
        assertNotEquals(json.get(0), json.get(1),
                "two findings in one file must not collapse into one GitLab issue / SARIF alert");
    }

    @Test
    void repeatedRunsOverTheSameReportAreByteIdentical() throws Exception {
        String first = export(new GitLabCodeQualityExporter(), twoEmptyMethods());
        String second = export(new GitLabCodeQualityExporter(), twoEmptyMethods());
        assertEquals(first, second, "occurrence suffixes must be assigned deterministically");
    }

    @Test
    void aFindingWithoutADuplicateKeepsItsBareBaselineIdentity() throws Exception {
        Violation single = emptyMethod(5);
        AnalysisReport report = new AnalysisReport(Path.of("/mock"), Map.of(), List.of(single), 1);

        JsonNode entry = mapper.readTree(export(new JsonReportExporter(), report)).at("/violations/0");

        assertEquals(Fingerprint.of(single), entry.get("fingerprint").asText(),
                "a baseline entry for this finding must still join to the JSON document");
    }

    @Test
    void identitiesAreUniqueAcrossTheWholeDocument() throws Exception {
        List<Violation> findings = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            findings.add(emptyMethod(5 + i));
        }
        AnalysisReport report = new AnalysisReport(Path.of("/mock"), Map.of(), findings, 1);

        List<String> identities = Fingerprint.exportedIdentities(findings);

        assertEquals(5, identities.stream().distinct().count());
        assertTrue(identities.get(0).matches("[0-9a-f]{16}"));
        assertEquals(identities.get(0) + ":3", identities.get(2));
    }

    /**
     * Issue #126: {@code --baseline-report} re-adds an accepted finding to the gate-visible list at
     * INFO. That copy used to rewrite subtype and message, so the JSON document published a
     * fingerprint that matched neither the baseline entry nor the SARIF {@code partialFingerprints}
     * in the same run.
     */
    @Test
    void aBaselineAcceptedFindingHasOneIdentityInJsonBaselineAndSarif() throws Exception {
        Violation accepted = emptyMethod(5);
        AnalysisReport report = new AnalysisReport(Path.of("/mock"), Map.of(), List.of(accepted), 1);
        Baseline baseline = new Baseline(Baseline.CURRENT_SCHEMA_VERSION, "test",
                List.of(new BaselineEntry(Fingerprint.of(accepted), accepted.ruleId(),
                        accepted.filePath(), accepted.subtype())));
        AnalysisReport filtered = BaselineFilter.filter(report, baseline, true);

        String identity = Fingerprint.of(accepted);
        assertEquals(identity, baseline.entries().get(0).fingerprint());

        JsonNode entry = mapper.readTree(export(new JsonReportExporter(), filtered)).at("/violations/0");
        assertEquals("INFO", entry.get("severity").asText(), "the copy stays renderer-friendly");
        assertEquals(identity, entry.get("fingerprint").asText(),
                "the JSON identity must be the baseline identity, not a rewritten copy");

        JsonNode sarif = mapper.readTree(export(new SarifReportExporter(), filtered))
                .at("/runs/0/results/0");
        assertEquals(identity, sarif.at("/partialFingerprints/aemAnalyserFingerprint~1v1").asText(),
                "the JSON and SARIF documents of one run must agree about the finding");
        assertEquals("accepted", sarif.at("/suppressions/0/status").asText());
    }
}
