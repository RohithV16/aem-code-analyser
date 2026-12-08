package io.github.rohithv16.aem.analyser.core.rules.impl;

import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.htl.HtlUnsafeContextFinding;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.RuleContext;
import io.github.rohithv16.aem.analyser.core.rules.RuleEvaluator;
import io.github.rohithv16.aem.analyser.core.util.HtlUnsafeContexts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Rule AEM-SEC-001: Unsafe HTL Context Bypass.
 *
 * <p>Flags {@code @ context='unsafe'} where the value reaches the response stream as text or as an
 * attribute value and so loses HTL's contextual escaping. Two production idioms are not sinks and
 * are skipped here (see {@link HtlUnsafeContexts} for why): an expression that supplies a
 * {@code data-sly-element} <em>name</em>, and an expression that is the whole body of a
 * {@code <script type="application/ld+json">} block. Both ship in Adobe's own components, and
 * neither has a safer context to recommend — reporting them produced findings whose remediation
 * could not be applied.
 */
public final class AemSec001Rule implements RuleEvaluator {

    @Override
    public String getRuleId() {
        return RuleId.AEM_SEC_001.id();
    }

    @Override
    public List<Violation> evaluate(RuleContext context) {
        List<Violation> violations = new ArrayList<>();
        if (context.htlUnsafeContexts() == null || context.htlUnsafeContexts().isEmpty()) {
            return violations;
        }

        Map<Path, String> templates = new HashMap<>();
        for (HtlUnsafeContextFinding finding : context.htlUnsafeContexts()) {
            if (isInert(templates, finding)) {
                continue;
            }
            // The rule is an ERROR-severity CWE-79 rule: every remaining '@ context='unsafe'' hit
            // disables HTL's contextual escaping, so the level must not depend on other text on the
            // same template line. A benign 'data-sly-element' attribute elsewhere on the line used to
            // downgrade a real stored-XSS sink to WARNING, which the default gate then ignored and
            // which contradicted the rule's own defaultConfiguration in SARIF.
            violations.add(new Violation(
                    RuleId.AEM_SEC_001.id(),
                    RuleId.AEM_SEC_001.defaultLevel(),
                    "UNSAFE_HTL_CONTEXT_BYPASS",
                    "HTL expression uses '@ context=\\'unsafe\\'' which disables automatic XSS protection: " + finding.snippet(),
                    relativePath(context, finding.filePath()),
                    new TextRegion(finding.line(), finding.column(), finding.line(), finding.column() + 18),
                    null,
                    "Replace '@ context=\\'unsafe\\'' with an appropriate safe context such as 'html', 'attribute', 'uri', or sanitize output using AntiSamy / XSSAPI.",
                    List.of()
            ));
        }

        return violations;
    }

    /** The template text is cached for the call: a file usually has several unsafe expressions. */
    private boolean isInert(Map<Path, String> templates, HtlUnsafeContextFinding finding) {
        String content = templates.computeIfAbsent(finding.filePath(), AemSec001Rule::read);
        if (content == null) {
            return false;
        }
        int offset = offsetOf(content, finding.line(), finding.column());
        return offset >= 0 && HtlUnsafeContexts.isInert(content, offset);
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Inverse of the scanner's line/column computation; {@code -1} when the position is past the end. */
    private static int offsetOf(String content, int line, int column) {
        int offset = 0;
        for (int remaining = line - 1; remaining > 0; remaining--) {
            int newline = content.indexOf('\n', offset);
            if (newline < 0) {
                return -1;
            }
            offset = newline + 1;
        }
        int position = offset + Math.max(0, column - 1);
        return position < content.length() ? position : -1;
    }

    private String relativePath(RuleContext context, java.nio.file.Path path) {
        return context.relativePath(path);
    }
}
