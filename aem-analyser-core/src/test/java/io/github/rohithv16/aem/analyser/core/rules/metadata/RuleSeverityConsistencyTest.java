package io.github.rohithv16.aem.analyser.core.rules.metadata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.rohithv16.aem.analyser.core.api.AnalysisContext;
import io.github.rohithv16.aem.analyser.core.api.DefaultAemCodeAnalyser;
import io.github.rohithv16.aem.analyser.core.baseline.Fingerprint;
import io.github.rohithv16.aem.analyser.core.export.SarifReportExporter;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Severity;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Severity is one contract with four published faces: the finding an evaluator emits, the catalogue
 * ({@code --list-rules}, {@code --explain}), the SARIF rule metadata and the generated reference
 * page. They drifted apart for AEM-CLOUD-009 and AEM-CLOUD-010 (#125): the findings were ERROR
 * while every catalogue surface published WARNING, because the level was written once per surface
 * instead of once per rule.
 *
 * <p>This test walks every registered rule and every finding the rule produces on the deliberate
 * defects in {@code validation/probes}. A rule whose evaluator names a severity the catalogue does
 * not declare fails here — whether the difference is a display bug or an unnoticed gate change.
 */
class RuleSeverityConsistencyTest {

    /** The same deliberately broken reactor {@code scripts/run-rule-probes.sh} analyses. */
    private static final Path PROBES = Path.of("..", "validation", "probes");

    private static AnalysisReport analyseProbes() throws Exception {
        assertTrue(Files.isDirectory(PROBES),
                "rule probes not found at " + PROBES.toAbsolutePath().normalize()
                        + "; run the tests from the aem-analyser-core module directory");
        return new DefaultAemCodeAnalyser().analyze(
                AnalysisContext.builder(PROBES).enableSonar(false).build());
    }

    /** SARIF levels are the wire form of the model severity. */
    private static String sarifLevel(Severity severity) {
        return switch (severity) {
            case ERROR -> "error";
            case WARNING -> "warning";
            case INFO -> "note";
        };
    }

    /**
     * The finding's level must be the level the catalogue declares for that rule and subtype. Every
     * active rule must fire at least once on the probes, so this walks the whole catalogue and not
     * only the rules that happen to be covered elsewhere.
     */
    @Test
    void everyFindingReportsTheSeverityTheCatalogueDeclaresForItsSubtype() throws Exception {
        AnalysisReport report = analyseProbes();

        Set<String> fired = new HashSet<>();
        for (Violation violation : report.violations()) {
            RuleId rule = RuleId.fromId(violation.ruleId());
            fired.add(rule.id());
            assertEquals(rule.severityFor(violation.subtype()), violation.severity(),
                    rule.id() + " subtype " + violation.subtype() + " must report the severity the"
                            + " catalogue declares; declared " + rule.declaredSeverities()
                            + ", emitted " + violation.severity());
        }

        List<String> silent = new ArrayList<>();
        for (RuleId rule : RuleId.values()) {
            if (!rule.isRetired() && !fired.contains(rule.id())) {
                silent.add(rule.id());
            }
        }
        assertTrue(silent.isEmpty(),
                "validation/probes no longer exercises every active rule, so this test stops"
                        + " covering them: " + silent);
    }

    /** The SARIF rule catalogue and each SARIF result agree with that same declaration. */
    @Test
    void sarifPublishesTheCataloguedSeverityAndEachResultItsOwn() throws Exception {
        AnalysisReport report = analyseProbes();
        StringWriter writer = new StringWriter();
        new SarifReportExporter().export(report, writer);
        JsonNode sarif = new ObjectMapper().readTree(writer.toString());

        JsonNode rules = sarif.at("/runs/0/tool/driver/rules");
        assertEquals(RuleId.values().length, rules.size(), "every registered id is advertised");
        for (JsonNode definition : rules) {
            String id = definition.path("id").asText();
            RuleId rule = RuleId.fromId(id);
            assertEquals(sarifLevel(rule.defaultLevel()),
                    definition.path("defaultConfiguration").path("level").asText(),
                    id + ": SARIF defaultConfiguration must be the catalogued severity");
        }

        Map<String, Violation> byFingerprint = new HashMap<>();
        for (Violation violation : report.violations()) {
            byFingerprint.putIfAbsent(Fingerprint.of(violation), violation);
        }
        JsonNode results = sarif.at("/runs/0/results");
        assertTrue(results.size() > 0, "the probes must produce findings");
        for (JsonNode result : results) {
            String fingerprint = result.path("partialFingerprints")
                    .path("aemAnalyserFingerprint/v1").asText();
            Violation violation = byFingerprint.get(fingerprint);
            assertNotNull(violation, "no analysed finding for SARIF result " + fingerprint);
            assertEquals(sarifLevel(violation.severity()), result.path("level").asText(),
                    violation.ruleId() + " result level must be the severity it was emitted with");
        }
    }

    /** The published page's front matter is generated from the catalogue, not from a second list. */
    @Test
    void everyRulePagePublishesTheCataloguedSeverity(@TempDir Path output) throws Exception {
        RuleDocsGenerator.writeAll(output);

        for (RuleId rule : RuleId.values()) {
            Path page = output.resolve("issues")
                    .resolve(RuleDocsGenerator.anchorFor(rule.id()))
                    .resolve("index.html");
            assertTrue(Files.isRegularFile(page), "missing page for " + rule.id());
            String published = Files.readString(page).lines()
                    .filter(line -> line.startsWith("rule_severity: "))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no rule_severity front matter in " + page));
            assertEquals("rule_severity: \"" + rule.defaultLevel().name() + "\"", published,
                    rule.id() + " page must publish the catalogued severity");
        }
    }

    /**
     * A declared narrowing is not dead weight: it must be visible through both catalogue views and
     * must differ from the rule's own level (the enum rejects a no-op declaration at construction).
     */
    @Test
    void everyDeclaredSubtypeNarrowingIsVisibleThroughBothCatalogueViews() {
        for (RuleId rule : RuleId.values()) {
            RuleDescriptor descriptor = RuleRegistry.forRule(rule);
            assertEquals(rule.subtypeSeverities(), descriptor.subtypeSeverities(), rule.id());
            for (Map.Entry<String, Severity> narrowing : rule.subtypeSeverities().entrySet()) {
                String subtype = narrowing.getKey();
                assertEquals(subtype.toUpperCase(Locale.ROOT), subtype, rule.id() + ": " + subtype);
                assertEquals(narrowing.getValue(), rule.severityFor(subtype), rule.id());
                assertEquals(narrowing.getValue(), descriptor.severityFor(subtype), rule.id());
                assertTrue(rule.declaredSeverities().contains(narrowing.getValue()), rule.id());
            }
            assertEquals(rule.defaultLevel(), rule.severityFor("A_SUBTYPE_THE_RULE_NEVER_DECLARED"),
                    rule.id() + " must report its own level for an undeclared subtype");
        }
    }
}
