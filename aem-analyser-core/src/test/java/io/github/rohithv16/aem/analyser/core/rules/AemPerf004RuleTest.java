package io.github.rohithv16.aem.analyser.core.rules;

import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraph;
import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraphBuilder;
import io.github.rohithv16.aem.analyser.core.model.perf.QueryTraversalFinding;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.impl.AemPerf004Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AEM-PERF-004 decides from the recorded call site, so these tests pin the verdict the parser writes:
 * a bare literal query is still a true positive, and both documented bounding forms are not.
 */
class AemPerf004RuleTest {

    @TempDir
    Path root;

    private List<Violation> evaluate(QueryTraversalFinding... findings) {
        ReferenceGraph graph = new ReferenceGraph();
        ReferenceGraphBuilder.GraphBuildResult result = new ReferenceGraphBuilder.GraphBuildResult(
                graph, Collections.emptySet(), Collections.emptySet(),
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), List.of(), List.of(), List.of(), List.of(findings), null);
        return new AemPerf004Rule().evaluate(
                new RuleContext(graph, result, Set.of(), null, Set.of(), root));
    }

    @Test
    void bareLiteralQueryIsStillReported() {
        List<Violation> violations = evaluate(new QueryTraversalFinding(
                root.resolve("SearchServlet.java"), 22, 9,
                "SELECT * FROM [nt:base]", "JCR-SQL2", false));

        assertEquals(1, violations.size());
        assertEquals("UNBOUNDED_QUERY", violations.get(0).subtype());
        assertTrue(violations.get(0).message().contains("JCR/Oak query"));
    }

    @Test
    void literalLimitClauseIsBounded() {
        List<Violation> violations = evaluate(new QueryTraversalFinding(
                root.resolve("SearchServlet.java"), 22, 9,
                "SELECT * FROM [cq:Page] WHERE ISDESCENDANTNODE(p, '/content') LIMIT 50", "JCR-SQL2", true));

        assertEquals(0, violations.size());
    }

    @Test
    void setLimitBoundedQueryIsNotReported() {
        List<Violation> violations = evaluate(new QueryTraversalFinding(
                root.resolve("SearchServlet.java"), 20, 19,
                "SELECT * FROM [cq:Page] AS p WHERE ISDESCENDANTNODE(p, '/content/myproj')", "JCR-SQL2", true));

        assertEquals(0, violations.size());
    }

    @Test
    void unboundedQueryBuilderSiteIsReported() {
        List<Violation> violations = evaluate(new QueryTraversalFinding(
                root.resolve("SearchServlet.java"), 40, 9, "",
                QueryTraversalFinding.QUERY_BUILDER, false));

        assertEquals(1, violations.size());
        assertEquals("UNBOUNDED_QUERY", violations.get(0).subtype());
        assertTrue(violations.get(0).message().contains("p.limit"));
        assertTrue(violations.get(0).remediation().contains("p.limit"));
    }

    @Test
    void pLimitBoundedQueryBuilderSiteIsNotReported() {
        List<Violation> violations = evaluate(new QueryTraversalFinding(
                root.resolve("SearchServlet.java"), 40, 9, "",
                QueryTraversalFinding.QUERY_BUILDER, true));

        assertEquals(0, violations.size());
    }
}
