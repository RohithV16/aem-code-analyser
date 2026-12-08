package io.github.rohithv16.aem.analyser.core.parser.java.visitor;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import io.github.rohithv16.aem.analyser.core.model.perf.QueryTraversalFinding;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Paired probes for the boundedness verdict AEM-PERF-004 reads. Each case has the shape that must be
 * reported and the shape that must stay silent, so a fix that trades one false positive for a false
 * negative fails here.
 */
class QueryBoundednessTest {

    private final Path file = Path.of("/mock/project/QueryService.java");

    /** Query call sites recorded for one method body; the body is wrapped in a class. */
    private List<QueryTraversalFinding> traversals(String body) {
        CompilationUnit cu = StaticJavaParser.parse(
                "import java.util.*; import com.day.cq.search.*;"
                        + " class QueryService { void run(javax.jcr.query.QueryManager qm,"
                        + " javax.jcr.Session session, QueryBuilder builder) throws Exception { "
                        + body + " } }");
        return new ResourceLeakVisitor().analyze(cu, file).traversalFindings();
    }

    private QueryTraversalFinding single(String body) {
        List<QueryTraversalFinding> findings = traversals(body);
        assertEquals(1, findings.size(), () -> "expected exactly one recorded call site: " + findings);
        return findings.get(0);
    }

    // ── #106: the word "limit" is not a limit clause ─────────────────────────────────────────────

    @Test
    void likePatternContainingTheWordLimitIsStillUnbounded() {
        QueryTraversalFinding finding = single("qm.createQuery(\"SELECT * FROM [dam:Asset] AS a \""
                + " + \"WHERE ISDESCENDANTNODE(a, '/content/dam') AND [dc:description] LIKE '%limit%'\","
                + " \"JCR-SQL2\");");

        assertFalse(finding.bounded(), "A LIKE value mentioning 'limit' is not a result limit");
    }

    @Test
    void nodetypeNamedRateLimitIsStillUnbounded() {
        QueryTraversalFinding finding = single(
                "qm.createQuery(\"SELECT * FROM [acme:RateLimit] AS r\", \"JCR-SQL2\");");

        assertFalse(finding.bounded(), "A bracketed nodetype containing 'limit' is not a result limit");
    }

    @Test
    void limitClauseIsBounded() {
        QueryTraversalFinding finding = single("qm.createQuery(\"SELECT * FROM [dam:Asset] AS a \""
                + " + \"WHERE ISDESCENDANTNODE(a, '/content/dam') LIMIT 25\", \"JCR-SQL2\");");

        assertTrue(finding.bounded(), "A LIMIT clause bounds the result set");
    }

    @Test
    void xpathMaxResultsOptionIsBounded() {
        QueryTraversalFinding finding = single(
                "qm.createQuery(\"//element(*, dam:Asset) (maxResults 20)\", \"xpath\");");

        assertTrue(finding.bounded(), "The XPath maxResults option bounds the result set");
    }

    // ── #105: the query text may live in a constant or a local variable ──────────────────────────

    private List<QueryTraversalFinding> parse(String source) {
        CompilationUnit cu = StaticJavaParser.parse(source);
        return new ResourceLeakVisitor().analyze(cu, file).traversalFindings();
    }

    @Test
    void queryHeldInAStaticConstantIsReported() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    static final String ASSET_QUERY =
                            "SELECT * FROM [dam:Asset] AS a WHERE ISDESCENDANTNODE(a, '/content/dam')";
                    void run(javax.jcr.query.QueryManager qm) throws Exception {
                        qm.createQuery(ASSET_QUERY, "JCR-SQL2");
                    }
                }
                """);

        assertEquals(1, findings.size(), () -> "A constant is still the query: " + findings);
        assertEquals("SELECT * FROM [dam:Asset] AS a WHERE ISDESCENDANTNODE(a, '/content/dam')",
                findings.get(0).queryString());
        assertFalse(findings.get(0).bounded());
    }

    @Test
    void queryHeldInALocalVariableIsReported() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    void run(javax.jcr.query.QueryManager qm) throws Exception {
                        String sql = "SELECT * FROM [cq:Page] AS p WHERE ISDESCENDANTNODE(p, '/content/acme')";
                        qm.createQuery(sql, "JCR-SQL2");
                    }
                }
                """);

        assertEquals(1, findings.size(), () -> "A local variable is still the query: " + findings);
        assertFalse(findings.get(0).bounded());
    }

    @Test
    void constantPassedToFindResourcesIsReported() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    private static final String ASSET_QUERY =
                            "SELECT * FROM [dam:Asset] AS a WHERE ISDESCENDANTNODE(a, '/content/dam')";
                    void run(org.apache.sling.api.resource.ResourceResolver resolver) {
                        resolver.findResources(ASSET_QUERY, "JCR-SQL2");
                    }
                }
                """);

        assertEquals(1, findings.size(), () -> "The query text is what decides, not where it lives: " + findings);
        assertEquals("JCR-SQL2", findings.get(0).queryLanguage());
    }

    @Test
    void constantWithALimitClauseStaysBounded() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    static final String PAGE_QUERY = "SELECT * FROM [cq:Page] AS p"
                            + " WHERE ISDESCENDANTNODE(p, '/content/acme') LIMIT 10";
                    void run(javax.jcr.query.QueryManager qm) throws Exception {
                        qm.createQuery(PAGE_QUERY, "JCR-SQL2");
                    }
                }
                """);

        assertEquals(1, findings.size());
        assertTrue(findings.get(0).bounded(), "The folded text carries the LIMIT clause");
    }

    @Test
    void queryTextFromARequestParameterIsNotRecorded() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    void run(javax.jcr.query.QueryManager qm, String requested) throws Exception {
                        String sql = requested.trim();
                        qm.createQuery(sql, "JCR-SQL2");
                    }
                }
                """);

        assertTrue(findings.isEmpty(),
                () -> "An unfoldeable string is not proof of any query text: " + findings);
    }

    // ── #103: a params map built by a helper is unreadable, not unbounded ────────────────────────

    @Test
    void paramsMapBuiltByAHelperMethodIsNotRecorded() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    private com.day.cq.search.QueryBuilder builder;
                    void run(javax.jcr.Session session) {
                        Map<String, String> params = buildParams();
                        builder.createQuery(PredicateGroup.create(params), session).getResult();
                    }
                    private Map<String, String> buildParams() {
                        Map<String, String> params = new HashMap<>();
                        params.put("path", "/content/acme");
                        params.put("p.limit", "50");
                        return params;
                    }
                }
                """);

        assertTrue(findings.isEmpty(),
                () -> "A map this file cannot read proves neither bounded nor unbounded: " + findings);
    }

    @Test
    void paramsMapBuiltInlineWithoutLimitIsRecordedAsUnbounded() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    private com.day.cq.search.QueryBuilder builder;
                    void run(javax.jcr.Session session) {
                        Map<String, String> params = new HashMap<>();
                        params.put("path", "/content/acme");
                        builder.createQuery(PredicateGroup.create(params), session).getResult();
                    }
                }
                """);

        assertEquals(1, findings.size(), () -> "The whole map was read and sets no p.limit: " + findings);
        assertTrue(findings.get(0).isQueryBuilder());
        assertFalse(findings.get(0).bounded());
    }

    @Test
    void inlineMapLiteralWithLimitIsNotRecordedAsUnbounded() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    private com.day.cq.search.QueryBuilder builder;
                    void run(javax.jcr.Session session) {
                        builder.createQuery(PredicateGroup.create(Map.of(
                                "path", "/content/acme", "p.limit", "20")), session).getResult();
                    }
                }
                """);

        assertEquals(1, findings.size());
        assertTrue(findings.get(0).bounded());
    }

    @Test
    void localMapWithExtraPutsAndNoLimitIsUnbounded() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    private com.day.cq.search.QueryBuilder builder;
                    void run(javax.jcr.Session session) {
                        Map<String, String> params = new HashMap<>();
                        params.put("path", "/content/acme");
                        params.put("type", "cq:Page");
                        builder.createQuery(PredicateGroup.create(params), session).getResult();
                    }
                }
                """);

        assertEquals(1, findings.size());
        assertFalse(findings.get(0).bounded());
    }

    // ── #104: the limit belongs to the query object, not to the name ─────────────────────────────

    @Test
    void setLimitInASiblingBranchDoesNotBoundTheOtherBranch() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    void run(boolean assets, javax.jcr.query.QueryManager qm) throws Exception {
                        if (assets) {
                            javax.jcr.query.Query q = qm.createQuery(
                                    "SELECT * FROM [dam:Asset] AS a WHERE ISDESCENDANTNODE(a, '/content/dam')",
                                    "JCR-SQL2");
                            q.getResult();
                        } else {
                            javax.jcr.query.Query q = qm.createQuery(
                                    "SELECT * FROM [dam:Asset] AS a WHERE ISDESCENDANTNODE(a, '/content/dam/x')",
                                    "JCR-SQL2");
                            q.setLimit(10);
                            q.getResult();
                        }
                    }
                }
                """);

        assertEquals(2, findings.size());
        assertFalse(findings.get(0).bounded(), "The branch without setLimit is unbounded");
        assertTrue(findings.get(1).bounded(), "The branch that sets the limit stays bounded");
    }

    @Test
    void limitOnThePreviousObjectDoesNotBoundAReassignedQuery() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    void run(javax.jcr.query.QueryManager qm) throws Exception {
                        javax.jcr.query.Query q = qm.createQuery(
                                "SELECT * FROM [cq:Page] AS p WHERE ISDESCENDANTNODE(p, '/content/acme')",
                                "JCR-SQL2");
                        q.setLimit(10);
                        q = qm.createQuery(
                                "SELECT * FROM [dam:Asset] AS a WHERE ISDESCENDANTNODE(a, '/content/dam')",
                                "JCR-SQL2");
                        q.getResult();
                    }
                }
                """);

        assertEquals(2, findings.size());
        assertTrue(findings.get(0).bounded(), "The first query object is limited");
        assertFalse(findings.get(1).bounded(), "The reassigned one is not");
    }

    @Test
    void conditionalSetLimitOnTheSameVariableDoesNotBound() {
        List<QueryTraversalFinding> findings = parse("""
                class S {
                    void run(boolean paged, javax.jcr.query.QueryManager qm) throws Exception {
                        javax.jcr.query.Query q = qm.createQuery(
                                "SELECT * FROM [dam:Asset] AS a WHERE ISDESCENDANTNODE(a, '/content/dam')",
                                "JCR-SQL2");
                        if (paged) {
                            q.setLimit(20);
                        }
                        q.getResult();
                    }
                }
                """);

        assertEquals(1, findings.size());
        assertFalse(findings.get(0).bounded(),
                "A limit applied on only one path does not bound the other");
    }
}
