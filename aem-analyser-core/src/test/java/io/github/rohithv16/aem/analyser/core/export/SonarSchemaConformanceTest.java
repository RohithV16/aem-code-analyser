package io.github.rohithv16.aem.analyser.core.export;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Severity;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.metadata.RuleRegistry;
import org.junit.jupiter.api.Test;

import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Conformance checks for the SonarQube Generic Issue Import format, mirroring the checks the
 * consumer actually performs in
 * {@code sonar-scanner-engine/.../externalissue/ExternalIssueReportValidator.java}:
 *
 * <ul>
 *   <li>the document must carry both {@code rules} and {@code issues};</li>
 *   <li>every rule needs {@code id}, {@code name} and {@code engineId}, a unique id, and a
 *       {@code type}/{@code severity} pair from the published enums;</li>
 *   <li>every issue needs a {@code ruleId} that exists in {@code rules} plus a
 *       {@code primaryLocation} with {@code message} and {@code filePath};</li>
 *   <li>an issue must <em>not</em> repeat {@code engineId}, {@code severity} or {@code type} -
 *       the validator throws "Deprecated 'severity' field found" and the analysis fails.</li>
 * </ul>
 */
class SonarSchemaConformanceTest {

    private static final Set<String> SEVERITIES = Set.of("BLOCKER", "CRITICAL", "MAJOR", "MINOR", "INFO");
    private static final Set<String> TYPES = Set.of("BUG", "VULNERABILITY", "CODE_SMELL");

    private static JsonNode export(AnalysisReport report) throws Exception {
        StringWriter writer = new StringWriter();
        new SonarReportExporter().export(report, writer);
        return new ObjectMapper().readTree(writer.toString());
    }

    private static AnalysisReport report(Violation... violations) {
        return new AnalysisReport(Path.of("/mock"), Map.of(), List.of(violations), 1);
    }

    private static Violation violation(String ruleId, Severity severity, String file, TextRegion region) {
        return new Violation(ruleId, severity, null, "Finding in " + file, file, region, null, null, List.of());
    }

    @Test
    void emittedDocumentSatisfiesTheGenericIssueFormat() throws Exception {
        Violation violation = new Violation(
                RuleId.AEM_SEC_001.id(), Severity.ERROR, "UNSAFE_HTL_CONTEXT_BYPASS",
                "Unsafe HTL context", "ui.apps/components/a/a.html",
                new TextRegion(5, 4, 5, 4), null, "Use html", List.of());
        JsonNode root = export(report(violation));

        // Both arrays are mandatory; an issues-only document is the deprecated shape.
        assertTrue(root.get("rules").isArray(), "the report must declare its rules");
        assertTrue(root.get("issues").isArray(), "the report must declare its issues");
        assertEquals(1, root.get("rules").size());
        assertEquals(1, root.get("issues").size());

        JsonNode rule = root.get("rules").get(0);
        assertEquals(RuleId.AEM_SEC_001.id(), rule.get("id").asText());
        assertFalse(rule.get("name").asText().isBlank());
        assertFalse(rule.get("description").asText().isBlank());
        assertEquals(SonarReportExporter.ENGINE_ID, rule.get("engineId").asText());
        assertTrue(TYPES.contains(rule.get("type").asText()), rule.get("type").asText());
        assertTrue(SEVERITIES.contains(rule.get("severity").asText()), rule.get("severity").asText());

        JsonNode issue = root.get("issues").get(0);
        assertEquals(RuleId.AEM_SEC_001.id(), issue.get("ruleId").asText());
        // The current format keeps engineId/severity/type on the rule; repeating them on the issue
        // makes ExternalIssueReportValidator throw "Deprecated '<field>' field found".
        assertNull(issue.get("engineId"), "issue must not repeat engineId");
        assertNull(issue.get("severity"), "issue must not repeat severity");
        assertNull(issue.get("type"), "issue must not repeat type");

        JsonNode primary = issue.get("primaryLocation");
        assertFalse(primary.get("message").asText().isBlank());
        assertFalse(primary.get("filePath").asText().isBlank());
        JsonNode range = primary.get("textRange");
        assertTrue(range.get("startLine").asInt() >= 1);
        assertTrue(range.get("startColumn").asInt() >= 0);
        if (range.get("startLine").asInt() == range.get("endLine").asInt()) {
            assertTrue(range.get("endColumn").asInt() > range.get("startColumn").asInt());
        }
    }

    /**
     * Every rule that raises an issue has to be declared, and every declaration has to be unique:
     * Sonar rejects an issue whose rule is not in {@code rules} ("rule with 'X' not present") and a
     * duplicate rule id ends the import.
     */
    @Test
    void everyIssueRuleIsDeclaredOnceAndOnlyOnce() throws Exception {
        List<Violation> violations = new ArrayList<>();
        for (var rule : RuleRegistry.all()) {
            violations.add(violation(rule.id(), Severity.WARNING, "ui.apps/a.html", new TextRegion(1, 1, 1, 2)));
            violations.add(violation(rule.id(), Severity.WARNING, "ui.apps/b.html", new TextRegion(2, 1, 2, 2)));
        }
        JsonNode root = export(report(violations.toArray(Violation[]::new)));

        Map<String, Integer> declared = new LinkedHashMap<>();
        for (JsonNode rule : root.get("rules")) {
            declared.merge(rule.get("id").asText(), 1, Integer::sum);
        }
        assertEquals(RuleRegistry.all().size(), declared.size(), "one rule object per rule id");
        assertTrue(declared.values().stream().allMatch(count -> count == 1), "duplicate rule id in rules[]");

        for (JsonNode issue : root.get("issues")) {
            assertTrue(declared.containsKey(issue.get("ruleId").asText()),
                    "issue ruleId " + issue.get("ruleId").asText() + " is not declared in rules[]");
        }
    }

    /**
     * Regression for #69: {@code SECURITY_HOTSPOT} is a model type, not a transport type. Sonar's
     * generic issue format accepts exactly three values, so every rule in the registry - including
     * AEM-QUAL-003 - must serialise to one of them.
     */
    @Test
    void everyRegistryRuleSerialisesToAnAllowedSonarType() throws Exception {
        List<Violation> violations = new ArrayList<>();
        for (var rule : RuleRegistry.all()) {
            violations.add(violation(rule.id(), Severity.INFO, "ui.apps/a.html", new TextRegion(1, 1, 1, 2)));
        }
        JsonNode rules = export(report(violations.toArray(Violation[]::new))).get("rules");

        String securityHotspotType = null;
        for (JsonNode rule : rules) {
            String type = rule.get("type").asText();
            assertTrue(TYPES.contains(type),
                    "rule " + rule.get("id").asText() + " emitted invalid Sonar type " + type);
            if ("AEM-QUAL-003".equals(rule.get("id").asText())) {
                securityHotspotType = type;
            }
        }
        assertEquals("VULNERABILITY", securityHotspotType,
                "a security-hotspot rule must be transported as a vulnerability");
    }

    /**
     * Sonar keeps severity on the rule, so a rule with findings at different levels cannot keep both.
     * The report must not downgrade an escalated finding: the declaration carries the worst level
     * seen in the run (and the rule default when it has no finding, which cannot happen here).
     */
    @Test
    void ruleSeverityIsTheWorstLevelOfItsFindings() throws Exception {
        JsonNode root = export(report(
                violation("AEM-CLOUD-009", Severity.WARNING, "all/pom.xml", new TextRegion(4, 1, 4, 2)),
                violation("AEM-CLOUD-009", Severity.ERROR, "ui.apps/pom.xml", new TextRegion(7, 1, 7, 2))));

        assertEquals("BLOCKER", root.get("rules").get(0).get("severity").asText(),
                "an escalated finding must not be downgraded to the other finding's level");
    }

    /** Every secondary location needs a filePath, a textRange and a startLine, or Sonar rejects it. */
    @Test
    void secondaryLocationsCarryTheirMandatoryFields() throws Exception {
        Violation violation = new Violation(
                "AEM-DUP-001", Severity.WARNING, "DUPLICATE_SERVLET",
                "Duplicate servlet path", "bundle/src/main/java/A.java", new TextRegion(4, 1, 4, 2),
                null, "Merge them",
                List.of(new io.github.rohithv16.aem.analyser.core.model.report.RelatedLocation(
                        "first registration", "bundle/src/main/java/B.java", new TextRegion(9, 5, 9, 20))));
        JsonNode secondary = export(report(violation)).get("issues").get(0).get("secondaryLocations").get(0);

        assertNotNull(secondary);
        assertFalse(secondary.get("filePath").asText().isBlank());
        assertTrue(secondary.get("textRange").get("startLine").asInt() >= 1);
    }
}
