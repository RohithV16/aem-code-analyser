package io.github.rohithv16.aem.analyser.core.rules.impl;

import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.perf.QueryTraversalFinding;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.RuleContext;
import io.github.rohithv16.aem.analyser.core.rules.RuleEvaluator;

import java.util.ArrayList;
import java.util.List;

/**
 * Rule AEM-PERF-003: Oak Query Traversal Risk.
 * Flags repository queries querying [nt:base] without indexed property filters or path scoping.
 */
public final class AemPerf003Rule implements RuleEvaluator {

    @Override
    public String getRuleId() {
        return RuleId.AEM_PERF_003.id();
    }

    @Override
    public List<Violation> evaluate(RuleContext context) {
        List<Violation> violations = new ArrayList<>();
        if (context.queryTraversals() == null) {
            return violations;
        }

        for (QueryTraversalFinding finding : context.queryTraversals()) {
            String queryText = finding.queryString() == null ? "" : finding.queryString();
            // The parser records every query call site; this rule owns the unconstrained traversal
            // shape: a statement that selects from [nt:base] (or element(*, nt:base)) and gives Oak no
            // path to walk instead. A WHERE clause is not such a restriction — an unindexed predicate
            // still forces a full traversal — so the test is for a path scope, not for a keyword.
            if (!selectsFromNtBase(queryText) || hasPathScope(queryText)) {
                continue;
            }
            TextRegion region = new TextRegion(finding.line(), finding.column(), finding.line(), finding.column() + 30);
            violations.add(new Violation(
                    RuleId.AEM_PERF_003.id(),
                    RuleId.AEM_PERF_003.defaultLevel(),
                    "OAK_QUERY_TRAVERSAL",
                    "Query '" + finding.queryString() + "' queries [nt:base] without a path restriction, risking Oak traversal errors.",
                    relativePath(context, finding.filePath()),
                    region,
                    null,
                    "Constrain the query with a specific nodetype (e.g. cq:Page, dam:Asset) and add a path scope (ISDESCENDANTNODE, ISCHILDNODE or a /jcr:root anchor).",
                    List.of()
            ));
        }

        return violations;
    }

    /** {@code FROM [nt:base]} in JCR-SQL2, or {@code element(*, nt:base)} / {@code element(*, *)} in XPath. */
    private static boolean selectsFromNtBase(String queryText) {
        return SQL2_NT_BASE.matcher(queryText).find()
                || XPATH_NT_BASE.matcher(queryText).find()
                || XPATH_ANY_NODETYPE.matcher(queryText).find();
    }

    /**
     * A restriction Oak can use as a starting point: a descendant/child constraint in JCR-SQL2 or a
     * {@code /jcr:root} path anchor in XPath.
     */
    private static boolean hasPathScope(String queryText) {
        return PATH_SCOPE.matcher(queryText).find();
    }

    private static final java.util.regex.Pattern SQL2_NT_BASE =
            java.util.regex.Pattern.compile("(?i)\\bfrom\\s+\\[?nt:base\\b");

    private static final java.util.regex.Pattern XPATH_NT_BASE =
            java.util.regex.Pattern.compile("(?i)\\belement\\(\\s*\\*\\s*,\\s*\\[?'?nt:base'?\\]?\\s*\\)");

    private static final java.util.regex.Pattern XPATH_ANY_NODETYPE =
            java.util.regex.Pattern.compile("(?i)\\belement\\(\\s*\\*\\s*,\\s*\\*\\s*\\)");

    private static final java.util.regex.Pattern PATH_SCOPE =
            java.util.regex.Pattern.compile("(?i)(\\bisdescendantnode\\s*\\(|\\bischildnode\\s*\\(|/jcr:root\\b)");

    private String relativePath(RuleContext context, java.nio.file.Path path) {
        return context.relativePath(path);
    }
}
