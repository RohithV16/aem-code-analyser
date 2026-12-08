package io.github.rohithv16.aem.analyser.core.export;

import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import io.github.rohithv16.aem.analyser.core.model.report.RelatedLocation;
import io.github.rohithv16.aem.analyser.core.model.report.Severity;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.metadata.RuleDescriptor;
import io.github.rohithv16.aem.analyser.core.rules.metadata.RuleRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * FEAT-REP-02: SonarQube Generic Issue Import JSON exporter.
 * Paths are normalized relative to the reactor root; coordinates are transformed to
 * the 0-based Sonar space with the strict {@code endColumn > startColumn} guarantee
 * when startLine == endLine.
 *
 * <p>Since SonarQube 10.8 the generic issue format is a {@code {rules, issues}} document: the
 * consumer's {@code ExternalIssueReportValidator} reads both fields, rejects an issue whose
 * {@code ruleId} is not declared in {@code rules}, and throws
 * {@code Deprecated 'severity' field found in the following report} when an issue repeats
 * {@code engineId}, {@code severity} or {@code type} instead of leaving them to its rule. A report
 * carrying only {@code issues} is still imported, but through the deprecated path, with
 * "External issues were imported with a deprecated format which will be removed soon" in the scan
 * log.</p>
 */
public final class SonarReportExporter implements ReportExporter {

    static final String ENGINE_ID = "aem-code-analyser";

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    @Override
    public ReportFormat getFormat() {
        return ReportFormat.SONAR;
    }

    @Override
    public void export(AnalysisReport report, Writer writer) throws ExportException {
        // Sonar keeps severity (and type) on the rule, not on the issue, so one rule cannot carry
        // two severities. Our model can: a rule escalates some of its findings (AEM-CLOUD-009 is an
        // ERROR when the embed path is wrong and a WARNING otherwise). Publishing the worst level
        // seen in this run is the only lossless-per-report choice - taking the rule default would
        // hide an escalation, and taking the first finding would depend on report order.
        Map<String, Severity> ruleSeverity = new LinkedHashMap<>();
        for (Violation violation : report.violations()) {
            ruleSeverity.merge(violation.ruleId(), violation.severity(),
                    (left, right) -> severityRank(left) <= severityRank(right) ? left : right);
        }

        List<Map<String, Object>> rules = new ArrayList<>(ruleSeverity.size());
        for (Map.Entry<String, Severity> entry : ruleSeverity.entrySet()) {
            rules.add(rule(entry.getKey(), entry.getValue()));
        }

        List<Map<String, Object>> issues = new ArrayList<>();
        for (Violation violation : report.violations()) {
            Map<String, Object> issue = new LinkedHashMap<>();
            issue.put("ruleId", violation.ruleId());
            Map<String, Object> primary = new LinkedHashMap<>();
            primary.put("message", violation.message());
            primary.put("filePath", violation.filePath());
            primary.put("textRange", textRange(violation.region()));
            issue.put("primaryLocation", primary);
            if (!violation.relatedLocations().isEmpty()) {
                List<Map<String, Object>> secondary = new ArrayList<>();
                for (RelatedLocation related : violation.relatedLocations()) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("message", related.message());
                    entry.put("filePath", related.filePath());
                    entry.put("textRange", textRange(related.region()));
                    secondary.add(entry);
                }
                issue.put("secondaryLocations", secondary);
            }
            issue.put("effortMinutes", effortMinutes(violation.ruleId()));
            issues.add(issue);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("rules", rules);
        root.put("issues", issues);
        try {
            mapper.writeValue(writer, root);
        } catch (IOException e) {
            throw new ExportException("Failed to serialize Sonar report: " + e.getMessage(), e);
        }
    }

    /** One {@code rules[]} entry: the metadata Sonar needs to register the external rule. */
    private Map<String, Object> rule(String ruleId, Severity severity) {
        RuleDescriptor descriptor = RuleRegistry.get(ruleId);
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("id", ruleId);
        rule.put("name", descriptor.name());
        rule.put("description", descriptor.shortDescription());
        rule.put("engineId", ENGINE_ID);
        rule.put("type", issueType(ruleId));
        rule.put("severity", sonarSeverity(severity));
        return rule;
    }

    private static int severityRank(Severity severity) {
        return switch (severity) {
            case ERROR -> 0;
            case WARNING -> 1;
            case INFO -> 2;
        };
    }

    /**
     * SonarQube coordinate transformation f_Sonar (0-based, endColumn > startColumn on same line).
     */
    static Map<String, Integer> textRange(TextRegion region) {
        int startLine = region.startLine();
        int endLine = region.endLine();
        int startColumn = Math.max(0, region.startColumn() - 1);
        int endColumn;
        if (startLine == endLine) {
            endColumn = Math.max(startColumn + 1, region.endColumn() - 1);
        } else {
            endColumn = Math.max(1, region.endColumn() - 1);
        }
        Map<String, Integer> range = new LinkedHashMap<>();
        range.put("startLine", startLine);
        range.put("startColumn", startColumn);
        range.put("endLine", endLine);
        range.put("endColumn", endColumn);
        return range;
    }

    private String sonarSeverity(Severity severity) {
        return switch (severity) {
            case ERROR -> "BLOCKER";
            case WARNING -> "MAJOR";
            case INFO -> "INFO";
        };
    }

    /**
     * SonarQube's Generic Issue Import format only accepts {@code BUG}, {@code VULNERABILITY} and
     * {@code CODE_SMELL}. {@code SECURITY_HOTSPOT} exists in our model (AEM-QUAL-003) but external
     * issues cannot be hotspots, so it is transported as a vulnerability. Mapping the model type
     * verbatim produced a file Sonar either drops the issue from or rejects outright.
     */
    private String issueType(String ruleId) {
        return switch (RuleRegistry.get(ruleId).type()) {
            case BUG -> "BUG";
            case CODE_SMELL -> "CODE_SMELL";
            case VULNERABILITY, SECURITY_HOTSPOT -> "VULNERABILITY";
        };
    }

    private int effortMinutes(String ruleId) {
        return RuleRegistry.get(ruleId).effortMinutes();
    }
}
