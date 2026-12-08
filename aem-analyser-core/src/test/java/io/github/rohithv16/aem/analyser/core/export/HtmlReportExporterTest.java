package io.github.rohithv16.aem.analyser.core.export;

import io.github.rohithv16.aem.analyser.core.baseline.Baseline;
import io.github.rohithv16.aem.analyser.core.baseline.BaselineEntry;
import io.github.rohithv16.aem.analyser.core.baseline.BaselineFilter;
import io.github.rohithv16.aem.analyser.core.baseline.Fingerprint;
import io.github.rohithv16.aem.analyser.core.history.RunSummary;
import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisDiagnostic;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import io.github.rohithv16.aem.analyser.core.model.report.CodeMetrics;
import io.github.rohithv16.aem.analyser.core.model.report.CoverageReport;
import io.github.rohithv16.aem.analyser.core.model.report.DiagnosticKind;
import io.github.rohithv16.aem.analyser.core.model.report.GateVerdict;
import io.github.rohithv16.aem.analyser.core.model.report.Severity;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HtmlReportExporterTest {

    @Test
    void testHtmlReportGeneration() throws Exception {
        Violation err = new Violation(
                "AEM-CLOUD-001",
                Severity.ERROR,
                "HARDCODED_CLOUD_SECRET",
                "Plaintext apiKey in config",
                "ui.config/com.example.Service.cfg.json",
                new TextRegion(5, 4, 5, 20),
                "com.example.Service",
                "Use $[secret:API_KEY]",
                List.of()
        );

        Violation warn = new Violation(
                "AEM-PERF-001",
                Severity.WARNING,
                "UNCLOSED_RESOURCE_RESOLVER",
                "Unclosed ResourceResolver",
                "core/MyService.java",
                new TextRegion(42, 10, 42, 30),
                null,
                "Wrap in try-with-resources",
                List.of()
        );

        CodeMetrics metrics = new CodeMetrics(
                10, 1500, 50, 10, 2, 3.3,
                List.of(new CodeMetrics.ClassDuplication("MyService", "core/MyService.java", 25, 200, 12.5))
        );

        CoverageReport cov = new CoverageReport(
                true, "jacoco.xml", 170, 200, 85.0, 30, 40, 75.0
        );

        AnalysisReport report = new AnalysisReport(
                Path.of("/workspace/project"),
                Map.of("components", 5, "configs", 2),
                List.of(err, warn),
                1250,
                cov,
                metrics
        );

        HtmlReportExporter exporter = new HtmlReportExporter();
        assertEquals(ReportFormat.HTML, exporter.getFormat());

        StringWriter writer = new StringWriter();
        exporter.export(report, writer);
        String html = writer.toString();

        assertTrue(html.contains("<!DOCTYPE html>"));
        assertTrue(html.contains("AEM Code Analyser"));
        assertTrue(html.contains("AEM-CLOUD-001"));
        assertTrue(html.contains("Plaintext apiKey in config"));
        assertTrue(html.contains("AEM-PERF-001"));
        assertTrue(html.contains("Unclosed ResourceResolver"));
        assertTrue(html.contains("85.0%"));
        assertTrue(html.contains("MyService"));
        assertTrue(html.contains("searchInput"));
    }

    @Test
    void deterministicForAFixedClock() throws Exception {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of("components", 1),
                List.of(violation("AEM-DEAD-001", "message", 1)), 10);
        java.time.Clock fixed = java.time.Clock.fixed(
                java.time.Instant.parse("2026-01-01T00:00:00Z"), java.time.ZoneOffset.UTC);
        HtmlReportExporter exporter = new HtmlReportExporter(fixed, 5000);

        StringWriter first = new StringWriter();
        StringWriter second = new StringWriter();
        exporter.export(report, first);
        exporter.export(report, second);

        assertEquals(first.toString(), second.toString());
    }

    /**
     * Reproducible mode: the timestamp is formatted in the fixed clock's zone (never the machine's)
     * and the wall-clock duration is dropped, so {@code sha256sum} of the report is a cache key.
     */
    @Test
    void reproducibleExportOmitsDurationAndIgnoresTheLocalTimezone() throws Exception {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "message", 1)), 1250);
        java.time.Clock fixed = java.time.Clock.fixed(
                java.time.Instant.ofEpochSecond(1_700_000_000L), java.time.ZoneOffset.UTC);

        String html = new HtmlReportExporter(fixed, 5000, List.of(), true).generateHtml(report);

        assertTrue(html.contains("Generated 2023-11-14 22:13:20 UTC"), html);
        assertFalse(html.contains("Analysis 1.25s"), html);
        assertEquals(html, new HtmlReportExporter(fixed, 5000, List.of(), true).generateHtml(report));
    }

    /** Without a fixed clock the duration is useful context and stays. */
    @Test
    void liveExportKeepsTheDuration() throws Exception {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "message", 1)), 1250);

        String html = new HtmlReportExporter(java.time.Clock.systemUTC(), 5000).generateHtml(report);

        assertTrue(html.contains("Analysis 1.25s"), html);
    }

    @Test
    void capsRenderedRowsAndKeepsTotals() throws Exception {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "one", 1), violation("AEM-DEAD-001", "two", 2),
                        violation("AEM-DEAD-001", "three", 3)), 10);

        String html = new HtmlReportExporter(java.time.Clock.systemUTC(), 2).generateHtml(report);

        assertTrue(html.contains("1 more violation(s) omitted"), html);
        assertTrue(html.contains(">3<"), "severity/total KPI must still include all violations");
    }

    @Test
    void escapesViolationText() throws Exception {
        Violation xss = new Violation("AEM-SEC-001", Severity.ERROR, null,
                "<script>alert(1)</script>", "core/<bad>.java",
                new TextRegion(1, 1, 1, 10), null, null, List.of());
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(xss), 10);

        String html = new HtmlReportExporter().generateHtml(report);

        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"), html);
        assertTrue(html.contains("core/&lt;bad&gt;.java"), html);
    }

    @Test
    void duplicateBlocksAreRenderedWithKindAndPreview() throws Exception {
        CodeMetrics.DuplicateBlock duplicateBlock = new CodeMetrics.DuplicateBlock(
                "core/Dup.java", 3, 5, "core/Orig.java", 10, 12, 3, 42);
        CodeMetrics metrics = new CodeMetrics(2, 20, 2, 3, 1, 15.0,
                List.of(new CodeMetrics.ClassDuplication("Dup", "core/Dup.java", 3, 20, 15.0)),
                List.of(duplicateBlock));
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(), 10, CoverageReport.notFound(), metrics);

        String html = new HtmlReportExporter(java.time.Clock.systemUTC(), 5000).generateHtml(report);

        assertTrue(html.contains("Duplicate Blocks (1)"), html);
        assertTrue(html.contains("core/Dup.java:3-5"), html);
        assertTrue(html.contains("core/Orig.java:10-12"), html);
        assertTrue(html.contains("Show duplicated lines"), html);
        assertTrue(html.contains("42"), html);
    }

    @Test
    void sonarRulesLinkToSonarSourceInsteadOfAMissingAnchor() {
        Violation sonar = new Violation("java:S2208", Severity.WARNING, null, "Wildcard import",
                "core/A.java", new TextRegion(1, 1, 1, 5), null, null, List.of());
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(sonar), 10);

        String html = new HtmlReportExporter().generateHtml(report);

        assertTrue(html.contains("https://rules.sonarsource.com/java/rule/S2208/"), html);
        assertFalse(html.contains("issues/#java:s2208"),
                "the issue reference has no anchor for embedded SonarJava rules");
    }

    @Test
    void everyAemRuleLinksToAnAnchorTheSiteActuallyPublishes() throws Exception {
        var output = java.nio.file.Files.createTempDirectory("rule-docs");
        try {
            io.github.rohithv16.aem.analyser.core.rules.metadata.RuleDocsGenerator.writeAll(output);
            String issues = java.nio.file.Files.readString(output.resolve("issues/index.html"));

            for (io.github.rohithv16.aem.analyser.core.rules.metadata.RuleDescriptor rule
                    : io.github.rohithv16.aem.analyser.core.rules.metadata.RuleRegistry.all()) {
                Violation violation = new Violation(rule.id(), rule.defaultSeverity(), null, "message",
                        "core/A.java", new TextRegion(1, 1, 1, 5), null, null, List.of());
                String html = new HtmlReportExporter()
                        .generateHtml(new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                                List.of(violation), 10));

                String anchor = rule.id().toLowerCase(java.util.Locale.ROOT);
                assertTrue(html.contains("issues/#" + anchor),
                        "dashboard must link " + rule.id() + " to its published anchor");
                assertTrue(issues.contains("id=\"" + anchor + "\""),
                        "issue reference must publish the anchor for " + rule.id());
            }
        } finally {
            try (var files = java.nio.file.Files.walk(output)) {
                files.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        java.nio.file.Files.deleteIfExists(path);
                    } catch (java.io.IOException ignored) {
                        // scratch directory
                    }
                });
            }
        }
    }

    private Violation violation(String ruleId, String message, int line) {
        return new Violation(ruleId, Severity.WARNING, null, message, "core/A.java",
                new TextRegion(line, 1, line, 10), null, null, List.of());
    }

    @Test
    void reportOnlyRunDoesNotClaimAFailedGate() {
        Violation error = new Violation("AEM-DEAD-004", Severity.ERROR, null, "missing class",
                "core/A.java", new TextRegion(3, 1, 3, 10), null, null, List.of());
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(error), 10)
                .withGateVerdict(GateVerdict.notEnforced("report-only run (--fail-on NONE)"));

        String html = new HtmlReportExporter().generateHtml(report);

        assertTrue(html.contains("GATE NOT ENFORCED"), html);
        assertFalse(html.contains("QUALITY GATE FAILED"),
                "a report-only run must not print a failure the exit code does not signal");
    }

    @Test
    void diagnosticsAreRenderedInRunHealthAndEscaped() {
        AnalysisDiagnostic diagnostic = new AnalysisDiagnostic(
                DiagnosticKind.JAVA_PARSE_ERROR, "core/Bad.java", "<script>boom</script>", 7);
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "message", 1)), 10,
                CoverageReport.notFound(), new CodeMetrics(0, 0, 0, 0, 0, 0.0), List.of(diagnostic));

        String html = new HtmlReportExporter().generateHtml(report);

        assertTrue(html.contains("Run Diagnostics (1)"), html);
        assertTrue(html.contains("JAVA_PARSE_ERROR"), html);
        assertTrue(html.contains("core/Bad.java:7"), html);
        assertTrue(html.contains("&lt;script&gt;boom&lt;/script&gt;"), html);
        assertFalse(html.contains("<script>boom</script>"), "diagnostic text must be escaped");
        assertTrue(html.contains("PASSED WITH 1 DIAGNOSTIC(S)"),
                "diagnostics must not look like a clean pass");
    }

    @Test
    void emptyDiagnosticsShowACleanState() {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "message", 1)), 10);

        String html = new HtmlReportExporter().generateHtml(report);

        assertTrue(html.contains("No parser or scan diagnostics"), html);
        assertTrue(html.contains("No findings are suppressed by a baseline"), html);
    }

    @Test
    void baselineAcceptedFindingsAreSeparatedFromActiveTotals() {
        Violation accepted = new Violation("AEM-DEAD-001", Severity.INFO, "SUPPRESSED_BY_BASELINE",
                "[baseline] accepted finding", "ui.config/accepted.cfg.json",
                new TextRegion(1, 1, 1, 10), "com.example.Pid", "remove it", List.of());
        Violation active = violation("AEM-CLOUD-001", "active finding", 2);
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(active, accepted), 10);

        String html = new HtmlReportExporter().generateHtml(report);

        assertTrue(html.contains("Violations Explorer (1)"), "active findings drive the explorer count");
        assertTrue(html.contains("Run Health (1)"), "accepted findings are counted in Run Health");
        assertTrue(html.contains("Accepted findings"), html);
        assertTrue(html.contains("[baseline] accepted finding"), html);
        assertTrue(html.contains("ui.config/accepted.cfg.json:1"), html);
    }

    /**
     * Issue #93: a normal baseline run (no --baseline-report) moves accepted findings to
     * {@link AnalysisReport#acceptedViolations()}, so the dashboard must read the model instead of
     * scanning violations() for the legacy SUPPRESSED_BY_BASELINE subtype. It previously showed
     * "Accepted findings 0" and "No findings are suppressed by a baseline" on exactly the run where
     * the console said "Baseline suppressed 2 accepted finding(s)".
     */
    @Test
    void baselineRunCountsAcceptedFindingsFromTheModel(@TempDir Path root) {
        Violation acceptedError = new Violation("AEM-CLOUD-001", Severity.ERROR, "HARDCODED_CLOUD_SECRET",
                "Plaintext apiKey in config", "ui.config/a.cfg.json",
                new TextRegion(1, 1, 1, 20), null, "Use a secret", List.of());
        Violation acceptedWarning = new Violation("AEM-PERF-001", Severity.WARNING, "UNCLOSED_RESOURCE_RESOLVER",
                "Unclosed ResourceResolver", "core/A.java",
                new TextRegion(4, 1, 4, 10), null, "Wrap in try-with-resources", List.of());
        Violation active = new Violation("AEM-DEAD-001", Severity.WARNING, "ORPHANED_CONFIGURATION",
                "A new orphaned configuration", "ui.config/b.cfg.json",
                new TextRegion(7, 1, 7, 10), null, null, List.of());
        AnalysisReport report = new AnalysisReport(root, Map.of(),
                List.of(acceptedError, acceptedWarning, active), 10);
        Baseline baseline = new Baseline(Baseline.CURRENT_SCHEMA_VERSION, "test", List.of(
                new BaselineEntry(Fingerprint.of(acceptedError), "AEM-CLOUD-001",
                        "ui.config/a.cfg.json", "HARDCODED_CLOUD_SECRET"),
                new BaselineEntry(Fingerprint.of(acceptedWarning), "AEM-PERF-001",
                        "core/A.java", "UNCLOSED_RESOURCE_RESOLVER")));

        AnalysisReport filtered = BaselineFilter.filter(report, baseline);
        assertEquals(1, filtered.violations().size(), "only the new finding stays gate-visible");
        assertEquals(2, filtered.acceptedViolations().size());

        String html = new HtmlReportExporter().generateHtml(filtered);

        assertTrue(html.contains("Accepted findings <span class=\"count\">2</span>"), html);
        assertTrue(html.contains("<div class=\"kpi__label\">Accepted</div>\n    <div class=\"kpi__value\">2</div>"),
                "the KPI strip must show the accepted count:\n" + html);
        assertTrue(html.contains("Run Health (2)"), "0 diagnostics + 2 accepted findings:\n" + html);
        assertTrue(html.contains("Violations Explorer (1)"),
                "accepted findings must stay out of the active explorer count:\n" + html);
        assertTrue(html.contains("pill--info\">Baseline</span>"), html);
        assertTrue(html.contains("Plaintext apiKey in config"), html);
        assertTrue(html.contains("Unclosed ResourceResolver"), html);
        assertFalse(html.contains("No findings are suppressed by a baseline"), html);
    }

    /**
     * --baseline-report keeps INFO SUPPRESSED_BY_BASELINE copies in violations() while the model
     * list also carries the real-level copies. The dashboard must count each finding once.
     */
    @Test
    void legacyBaselineReportModeDoesNotDoubleCountAcceptedFindings(@TempDir Path root) {
        Violation accepted = new Violation("AEM-DEAD-001", Severity.ERROR, "ORPHANED_CONFIGURATION",
                "Orphaned configuration", "ui.config/a.cfg.json",
                new TextRegion(1, 1, 1, 10), null, null, List.of());
        AnalysisReport report = new AnalysisReport(root, Map.of(), List.of(accepted), 10);
        Baseline baseline = new Baseline(Baseline.CURRENT_SCHEMA_VERSION, "test", List.of(
                new BaselineEntry(Fingerprint.of(accepted), "AEM-DEAD-001",
                        "ui.config/a.cfg.json", "ORPHANED_CONFIGURATION")));

        AnalysisReport filtered = BaselineFilter.filter(report, baseline, true);
        assertEquals(1, filtered.violations().size(), "legacy mode keeps one INFO copy");
        assertEquals(1, filtered.acceptedViolations().size());

        String html = new HtmlReportExporter().generateHtml(filtered);

        assertTrue(html.contains("Accepted findings <span class=\"count\">1</span>"), html);
        assertTrue(html.contains("Run Health (1)"), html);
        assertTrue(html.contains("pill--info\">Baseline</span>"), html);
        assertFalse(html.contains("No findings are suppressed by a baseline"), html);
    }

    @Test
    void dashboardExposesExplorerExportAndAccessibilityControls() {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "message", 1)), 10);

        String html = new HtmlReportExporter().generateHtml(report);

        assertTrue(html.contains("id=\"themeToggle\""), html);
        assertTrue(html.contains("id=\"groupBy\""), html);
        assertTrue(html.contains("id=\"exportCsv\""), html);
        assertTrue(html.contains("id=\"exportJson\""), html);
        assertTrue(html.contains("id=\"copyMarkdown\""), html);
        assertTrue(html.contains("id=\"copyLink\""), html);
        assertTrue(html.contains("id=\"resultCount\""), html);
        assertTrue(html.contains("data-sort=\"rule\""), html);
        assertTrue(html.contains("aria-live=\"polite\""), html);
        assertTrue(html.contains("role=\"tablist\""), html);
        assertTrue(html.contains("aria-selected=\"true\""), html);
        assertTrue(html.contains("@media print"), html);
        assertTrue(html.contains("prefers-color-scheme: dark"), html);
        assertTrue(html.contains("<noscript>"), html);
    }

    @Test
    void reportHeadCarriesSocialMetadataAndStaysOutOfTheIndex() {
        Violation error = new Violation("AEM-CLOUD-001", Severity.ERROR, null, "plaintext secret",
                "ui.config/a.cfg.json", new TextRegion(1, 1, 1, 10), null, null, List.of());
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/portfolio"), Map.of(),
                List.of(error, violation("AEM-PERF-001", "unclosed resolver", 2)), 10);

        String html = new HtmlReportExporter(java.time.Clock.systemUTC(), 5000, List.of(),
                "https://rohithv16.github.io/aem-code-analyser/demo/").generateHtml(report);

        assertTrue(html.contains("<meta name=\"robots\" content=\"noindex\">"), html);
        assertTrue(html.contains("<meta name=\"description\" content=\"AEM Code Analyser report — 2 findings "
                + "(1 error, 1 warning) for portfolio.\">"), html);
        assertTrue(html.contains("<meta property=\"og:title\" content=\"AEM Code Analyser — 2 findings\">"), html);
        assertTrue(html.contains("<meta property=\"og:description\""), html);
        assertTrue(html.contains("<meta property=\"og:url\" content=\"https://rohithv16.github.io/"
                + "aem-code-analyser/demo/\">"), html);
        assertTrue(html.contains("<link rel=\"canonical\" href=\"https://rohithv16.github.io/"
                + "aem-code-analyser/demo/\">"), html);
        assertTrue(html.contains("<meta name=\"twitter:card\" content=\"summary\">"), html);
    }

    @Test
    void reportWithoutAPublishedUrlEmitsNoCanonical() {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "message", 1)), 10);

        String html = new HtmlReportExporter(java.time.Clock.systemUTC(), 5000, List.of(), null)
                .generateHtml(report);

        assertFalse(html.contains("rel=\"canonical\""), "a build artefact has no canonical URL");
        assertFalse(html.contains("og:url\""), "og:url without a published location would be a 404");
        assertTrue(html.contains("noindex"), "an unpublished report must still stay out of the index");
    }

    @Test
    void violationValuesAreEscapedIntoDataAttributes() {
        Violation xss = new Violation("AEM-SEC-001", Severity.ERROR, null,
                "quote \" and <tag>", "core/<bad>.java",
                new TextRegion(1, 1, 1, 10), null, "fix \"it\"", List.of());
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(xss), 10);

        String html = new HtmlReportExporter().generateHtml(report);

        assertTrue(html.contains("data-message=\"quote &quot; and &lt;tag&gt;\""), html);
        assertTrue(html.contains("data-remediation=\"fix &quot;it&quot;\""), html);
    }

    /**
     * The dashboard ships its own script, so every line in it has to be JavaScript. A Java-style
     * {@code string.equals(x)} reads as valid enough to survive review but throws
     * {@code TypeError: "x".equals is not a function} in the browser; in {@code restoreFromHash()}
     * that aborts tab restoration and the result counter for any URL whose {@code #tab=} value is
     * not one of the six known ids.
     */
    @Test
    void inlineScriptIsJavaScriptNotJava() {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "message", 1)), 10);

        String html = new HtmlReportExporter().generateHtml(report);

        StringBuilder script = new StringBuilder();
        int from = 0;
        while (true) {
            int open = html.indexOf("<script>", from);
            if (open < 0) {
                break;
            }
            int close = html.indexOf("</script>", open);
            script.append(html, open, close);
            from = close;
        }
        assertFalse(script.isEmpty(), "the dashboard must ship its script inline");
        for (String javaOnly : List.of(".equals(", ".length()", ".size()")) {
            assertFalse(script.toString().contains(javaOnly),
                    "a Java method call cannot run in the browser: " + javaOnly);
        }
        assertTrue(script.toString().contains("if (id !== 'tab-violations')"),
                "an unknown #tab= value must fall back to the violations tab");
    }

    // ------------------------------------------------------- accessibility

    /**
     * The tab strip is the primary navigation. A {@code <button>} without {@code type} defaults to
     * {@code submit} the moment the dashboard is embedded in a form, and an unlabelled or
     * uncontrolled tab tells assistive technology nothing about what it switches.
     */
    @Test
    void tabButtonsAreExplicitTypeButtonAndControlTheirPanel() {
        String html = reportWithOneFinding();

        java.util.regex.Matcher tabs = java.util.regex.Pattern
                .compile("<button class=\"tab[^\"]*\"[^>]*>").matcher(html);
        int count = 0;
        int selected = 0;
        while (tabs.find()) {
            count++;
            String tag = tabs.group();
            assertTrue(tag.contains("type=\"button\""), "tab must not default to submit: " + tag);
            assertTrue(tag.contains("role=\"tab\""), "tab must carry role=tab: " + tag);
            assertTrue(tag.contains("aria-controls=\"tab-"), "tab must name its panel: " + tag);
            assertTrue(tag.contains("aria-selected="), "tab must publish its selected state: " + tag);
            if (tag.contains("aria-selected=\"true\"")) {
                selected++;
                assertTrue(tag.contains("tabindex=\"0\""), "the selected tab must be in the tab order");
            } else {
                assertTrue(tag.contains("tabindex=\"-1\""),
                        "unselected tabs must use a roving tabindex, not six Tab stops");
            }
        }
        assertEquals(6, count, "every section renders a tab");
        assertEquals(1, selected, "exactly one tab is selected");
    }

    /**
     * Every tone pair the chips, keys and muted text use has to clear WCAG AA (4.5:1) in both
     * themes. Derived from the shipped stylesheet, so a palette edit cannot quietly fail it.
     */
    @Test
    void toneColoursMeetWcagAaInBothThemes() {
        String html = reportWithOneFinding();
        String styles = html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
        Map<String, String> light = cssVars(styles, ":root");
        Map<String, String> dark = cssVars(styles, "[data-theme=\"dark\"]");

        for (Map.Entry<String, Map<String, String>> theme : Map.of("light", light, "dark", dark).entrySet()) {
            Map<String, String> vars = theme.getValue();
            assertFalse(vars.isEmpty(), theme.getKey() + " palette must be parseable");
            for (String[] pair : new String[][] {
                    {"muted", "surface"}, {"muted", "paper"}, {"ink", "paper"}, {"ink-2", "surface"},
                    {"accent", "surface"}, {"err", "err-soft"}, {"warn", "warn-soft"},
                    {"info", "info-soft"}, {"ok", "ok-soft"}}) {
                double ratio = contrast(vars.get(pair[0]), vars.get(pair[1]));
                assertTrue(ratio >= 4.5, theme.getKey() + ": " + pair[0] + " on " + pair[1]
                        + " is " + String.format(Locale.ROOT, "%.2f", ratio) + ":1, below AA 4.5:1");
            }
        }
    }

    /**
     * The permalink affordance and the selected chip's count used to be faded with opacity, which
     * took them to 2.4:1 and 1.8:1. Opacity on text cannot be tuned into contrast; the colours are
     * now opaque, and the group-count badge no longer prints paper on line-strong (1.5:1).
     */
    @Test
    void mutedControlsAreNotFadedBelowContrast() {
        String html = reportWithOneFinding();
        String styles = html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));

        assertFalse(styles.contains(".permalink {") && styles.contains("opacity: .6"),
                "the finding permalink must not fade its own text");
        assertFalse(styles.contains(".chip.is-active span { color: inherit; opacity: .7"),
                "the selected chip's count must stay above 4.5:1");
        assertTrue(styles.contains(".chip.is-active span { color: inherit; font-weight: 600; }"), styles);
        assertFalse(styles.contains("background: var(--line-strong); color: var(--paper)"),
                "paper on line-strong is 1.5:1");
        assertTrue(styles.contains("background: var(--ink-2); color: var(--paper)"), styles);
    }

    /**
     * The initial sort is severity ascending. Announcing that in the static markup means it is true
     * before the script runs (and when it is blocked), instead of only after updateSortIndicators().
     */
    @Test
    void sortableHeadersDeclareTheirInitialSortState() {
        String html = reportWithOneFinding();

        assertTrue(html.contains("data-sort=\"severity\" tabindex=\"0\" aria-sort=\"ascending\""), html);
        assertTrue(html.contains("data-sort=\"rule\" tabindex=\"0\" aria-sort=\"none\""), html);
        assertTrue(html.contains("data-sort=\"path\" tabindex=\"0\" aria-sort=\"none\""), html);
    }

    /** A table with no caption has no accessible name, so it is not a destination in AT. */
    @Test
    void everyTableHasACaption() {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "message", 1)), 10,
                CoverageReport.notFound(), new CodeMetrics(0, 0, 0, 0, 0, 0.0),
                List.of(new AnalysisDiagnostic(DiagnosticKind.JAVA_PARSE_ERROR, "core/Bad.java", "boom", 3)));
        String html = new HtmlReportExporter(java.time.Clock.systemUTC(), 5000,
                List.of(new RunSummary("2026-01-01T00:00:00Z", "1.0.0", 1, 0, 1, 0, 0.0, 10)))
                .generateHtml(report);

        int tables = occurrences(html, "<table");
        int captions = occurrences(html, "<caption class=\"visually-hidden\">");
        assertEquals(tables, captions, "every table needs a caption:\n" + html);
        assertTrue(html.contains("<caption class=\"visually-hidden\">Active findings, sortable by "
                + "severity, rule and location</caption>"), html);
    }

    /** A bar chart exposed as an image must say what the bars add up to, not just what they are. */
    @Test
    void severityBarLabelCarriesTheCounts() {
        Violation error = new Violation("AEM-SEC-001", Severity.ERROR, null, "boom", "core/A.java",
                new TextRegion(1, 1, 1, 5), null, null, List.of());
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(error, violation("AEM-PERF-001", "warn", 2), violation("AEM-PERF-001", "warn", 3)), 10);

        String html = new HtmlReportExporter().generateHtml(report);

        assertTrue(html.contains("aria-label=\"Severity distribution: 1 error, 2 warnings, 0 info\""), html);
    }

    /**
     * Below 760px the stacked layout hides the table header row, which took the only sort control
     * with it. A labelled select mirrors the same state and survives the breakpoint.
     */
    @Test
    void sortControlIsLabelledAndCoversEverySortableColumn() {
        String html = reportWithOneFinding();

        assertTrue(html.contains("<label class=\"field\" for=\"sortBy\">Sort"), html);
        assertTrue(html.contains("<select id=\"sortBy\">"), html);
        for (String option : List.of("severity:asc", "severity:desc", "rule:asc", "rule:desc",
                "path:asc", "path:desc")) {
            assertTrue(html.contains("value=\"" + option + "\""), "sort control must offer " + option);
        }
        assertTrue(html.contains("if (sortBy) sortBy.value = sortKey + ':' + sortDir;"),
                "a header click has to write the sort back into the select");
        assertTrue(html.contains("sortBy.addEventListener('change'"), html);
    }

    /** The result counter must report the findings that exist, not just the rows that fit. */
    @Test
    void explorerCounterReportsTheRealTotalWhenRowsAreCapped() {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "one", 1), violation("AEM-DEAD-001", "two", 2),
                        violation("AEM-DEAD-001", "three", 3), violation("AEM-DEAD-001", "four", 4),
                        violation("AEM-DEAD-001", "five", 5)), 10);

        String html = new HtmlReportExporter(java.time.Clock.systemUTC(), 2).generateHtml(report);

        assertTrue(html.contains("<table id=\"violationsTable\" data-total=\"5\">"), html);
        assertTrue(html.contains("var tableTotal = table ? Number(table.getAttribute('data-total')) || 0 : 0;"), html);
        assertTrue(html.contains("' findings shown'") && html.contains("' not rendered'"), html);
    }

    /**
     * A stale bookmark must not be able to hide every row behind a filter no chip represents. The
     * deep link is validated against the state the page can actually render.
     */
    @Test
    void deepLinkValuesOutsideTheRenderedStateAreIgnored() {
        String html = reportWithOneFinding();
        String script = html.substring(html.lastIndexOf("<script>"));

        assertTrue(script.contains("if (severity === 'ERROR' || severity === 'WARNING'"
                + " || severity === 'INFO')"), script);
        assertTrue(script.contains("if (group === 'rule' || group === 'file')"), script);
        assertTrue(script.contains("if (parts[0] === 'severity' || parts[0] === 'rule'"
                + " || parts[0] === 'path')"), script);
        assertTrue(script.contains("if (button.getAttribute('data-category') === category) knownCategory = true;"),
                "category is validated against the chips the report rendered");
        assertFalse(script.contains("if (params.get('severity')) activeFilter"),
                "an unchecked hash value must not become the filter");
    }

    /**
     * A deep link edited after load must be followed, not only at first paint: before this the
     * address bar and the dashboard could disagree until a reload.
     */
    @Test
    void deepLinksChangedAfterLoadAreFollowed() {
        String html = reportWithOneFinding();
        String script = html.substring(html.lastIndexOf("<script>"));

        int handler = script.indexOf("window.addEventListener('hashchange'");
        assertTrue(handler > 0, "the dashboard must follow a deep link changed after load");
        String block = script.substring(handler, Math.min(handler + 240, script.length()));
        assertTrue(block.contains("restoreFromHash();"), block);
        assertTrue(block.contains("updateCount();"), block);
    }

    // ---------------------------------------------------------- robustness

    /**
     * Messages are linter text: they can contain markup, quotes, ampersands and newlines. All of it
     * has to stay text in both the data attributes the exports read and the visible finding.
     */
    @Test
    void markupQuotesAndNewlinesInAMessageStayText() {
        String message = "<b>angle</b> & \"quote\" 'apos'\nsecond </script><img src=x onerror=alert(1)>";
        Violation hostile = new Violation("AEM-QUAL-001", Severity.ERROR, null, message,
                "core/<bad>.java", new TextRegion(3, 1, 3, 10), null, null, List.of());

        String html = new HtmlReportExporter().generateHtml(new AnalysisReport(
                Path.of("/workspace/project"), Map.of(), List.of(hostile), 10));

        assertTrue(html.contains("data-message=\"&lt;b&gt;angle&lt;/b&gt; &amp; &quot;quote&quot; "
                + "&#x27;apos&#x27;&#10;second &lt;/script&gt;&lt;img src=x onerror=alert(1)&gt;\""), html);
        assertTrue(html.contains("<p class=\"finding\">&lt;b&gt;angle&lt;/b&gt;"), html);
        assertFalse(html.contains("<b>angle</b>"), "a message must never become markup");
        assertFalse(html.contains("<img src=x"), "a message must not inject an element");
        assertTrue(html.endsWith("</html>"), "hostile text must not truncate the document");
    }

    /** A generated path can be 1000 characters with no separator; it must wrap, not overflow. */
    @Test
    void aThousandCharacterPathIsEscapedAndBreakable() {
        String longPath = "ui.apps/src/main/content/jcr_root/apps/" + "x".repeat(1000) + "/comp<onent>.html";
        Violation deep = new Violation("AEM-COMP-001", Severity.WARNING, null, "classic component",
                longPath, new TextRegion(1, 1, 1, 5), null, null, List.of());

        String html = new HtmlReportExporter().generateHtml(new AnalysisReport(
                Path.of("/workspace/project"), Map.of(), List.of(deep), 10));

        assertTrue(longPath.length() > 1000);
        assertFalse(html.contains(longPath), "the raw path must be escaped in the markup");
        assertTrue(html.contains("comp&lt;onent&gt;.<wbr>html"), html);
        assertTrue(html.contains("<wbr>"), "a long path needs break opportunities");
        assertTrue(html.contains("data-path=\"ui.apps/src/main/content/jcr_root/apps/"),
                "the export attribute keeps the raw path");
        assertTrue(html.endsWith("</html>"));
    }

    /** 400 findings is the realistic upper end; every row renders and the document stays whole. */
    @Test
    void fourHundredFindingsRenderEveryRow() {
        List<Violation> many = new java.util.ArrayList<>();
        for (int i = 0; i < 400; i++) {
            many.add(new Violation("AEM-DEAD-001",
                    i % 3 == 0 ? Severity.ERROR : i % 3 == 1 ? Severity.WARNING : Severity.INFO,
                    null, "synthetic finding " + i, "core/File" + (i % 40) + ".java",
                    new TextRegion(i + 1, 1, i + 1, 5), null, null, List.of()));
        }

        String html = new HtmlReportExporter(java.time.Clock.systemUTC(), 5000).generateHtml(
                new AnalysisReport(Path.of("/workspace/project"), Map.of(), many, 10));

        assertEquals(400, occurrences(html, "<tr class=\"violation-row\""));
        assertTrue(html.contains("<table id=\"violationsTable\" data-total=\"400\">"), html);
        assertTrue(html.contains("Violations Explorer (400)"), html);
        assertTrue(html.endsWith("</html>"));
    }

    // ------------------------------------------------------------- helpers

    private String reportWithOneFinding() {
        AnalysisReport report = new AnalysisReport(Path.of("/workspace/project"), Map.of(),
                List.of(violation("AEM-DEAD-001", "message", 1)), 10);
        return new HtmlReportExporter().generateHtml(report);
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + needle.length())) {
            count++;
        }
        return count;
    }

    /** Reads {@code --name: #hex} declarations out of one CSS block. */
    private static Map<String, String> cssVars(String styles, String selector) {
        java.util.regex.Matcher block = java.util.regex.Pattern
                .compile(java.util.regex.Pattern.quote(selector) + "\\s*\\{(.*?)\\}", java.util.regex.Pattern.DOTALL)
                .matcher(styles);
        Map<String, String> vars = new java.util.LinkedHashMap<>();
        if (!block.find()) {
            return vars;
        }
        java.util.regex.Matcher declaration = java.util.regex.Pattern
                .compile("--([\\w-]+)\\s*:\\s*(#[0-9a-fA-F]{3,8})").matcher(block.group(1));
        while (declaration.find()) {
            vars.put(declaration.group(1), declaration.group(2));
        }
        return vars;
    }

    /** WCAG 2.x relative luminance and contrast ratio. */
    private static double contrast(String foreground, String background) {
        double a = luminance(foreground);
        double b = luminance(background);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(String hex) {
        String h = hex.substring(1);
        if (h.length() == 3) {
            h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
        }
        double[] channels = new double[3];
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16) / 255.0;
            channels[i] = c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
    }
}
