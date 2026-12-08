package io.github.rohithv16.aem.analyser.core.rules;

import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraph;
import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraphBuilder;
import io.github.rohithv16.aem.analyser.core.model.perf.QueryTraversalFinding;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.impl.AemPerf003Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AEM-PERF-003 is documented as "lacks a path or nodetype restriction", so these tests pin the
 * predicate to a restriction test rather than to the presence of the word WHERE: the rule card's own
 * before/after pair is the first matched pair here.
 */
class AemPerf003RuleTest {

    @TempDir
    Path root;

    private List<Violation> evaluate(String queryText) {
        ReferenceGraph graph = new ReferenceGraph();
        ReferenceGraphBuilder.GraphBuildResult result = new ReferenceGraphBuilder.GraphBuildResult(
                graph, Collections.emptySet(), Collections.emptySet(),
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), List.of(), List.of(), List.of(), List.of(
                        new QueryTraversalFinding(root.resolve("QueryShapes.java"), 12, 19,
                                queryText, "JCR-SQL2", false)), null);
        return new AemPerf003Rule().evaluate(
                new RuleContext(graph, result, Set.of(), null, Set.of(), root));
    }

    // ── #113: a WHERE clause is not a path restriction ───────────────────────────────────────────

    @Test
    void whereOnlyPredicateOnNtBaseIsReported() {
        List<Violation> violations = evaluate(
                "SELECT * FROM [nt:base] AS s WHERE [sling:resourceType] = 'acme/components/card'");

        assertEquals(1, violations.size(),
                () -> "The rule card's own before example must be flagged: " + violations);
        assertEquals("OAK_QUERY_TRAVERSAL", violations.get(0).subtype());
    }

    @Test
    void unindexedPredicateOnNtBaseIsReported() {
        List<Violation> violations = evaluate(
                "SELECT * FROM [nt:base] AS s WHERE LOWER([jcr:title]) LIKE '%card%'");

        assertEquals(1, violations.size(),
                () -> "An unindexed predicate is not a traversal guard: " + violations);
    }

    @Test
    void bareNtBaseSelectIsReported() {
        List<Violation> violations = evaluate("SELECT * FROM [nt:base] AS s");

        assertEquals(1, violations.size());
    }

    @Test
    void xpathElementNtBaseWithoutPathIsReported() {
        List<Violation> violations = evaluate("//element(*, nt:base)");

        assertEquals(1, violations.size());
    }

    @Test
    void isDescendantNodeRestrictionStaysSilent() {
        List<Violation> violations = evaluate("SELECT * FROM [nt:base] AS s"
                + " WHERE ISDESCENDANTNODE(s, '/content/acme')"
                + " AND [sling:resourceType] = 'acme/components/card'");

        assertTrue(violations.isEmpty(), () -> "The rule card's after example is clean: " + violations);
    }

    @Test
    void xpathJcrRootBaseStaysSilent() {
        List<Violation> violations = evaluate("//jcr:root/content/acme//element(*, nt:base)");

        assertTrue(violations.isEmpty(), () -> "A path anchor is a restriction: " + violations);
    }

    @Test
    void specificNodetypeQueryIsNotThisRulesBusiness() {
        List<Violation> violations = evaluate(
                "SELECT * FROM [cq:Page] AS p WHERE [jcr:content/cq:template] = '/conf/acme/template'");

        assertTrue(violations.isEmpty(),
                () -> "A narrowed nodetype is not a traversal of nt:base: " + violations);
    }

    @Test
    void wordWhereInsideAValueDoesNotMaskTheTraversal() {
        List<Violation> violations = evaluate(
                "SELECT * FROM [nt:base] AS s WHERE [jcr:title] = 'nowhere'");

        assertEquals(1, violations.size(),
                () -> "A literal containing 'where' must not stand in for a restriction: " + violations);
    }
}
