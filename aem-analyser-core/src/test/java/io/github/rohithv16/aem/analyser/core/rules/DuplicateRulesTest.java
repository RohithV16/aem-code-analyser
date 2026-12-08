package io.github.rohithv16.aem.analyser.core.rules;

import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraph;
import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraphBuilder;
import io.github.rohithv16.aem.analyser.core.model.graph.ConfigFormat;
import io.github.rohithv16.aem.analyser.core.model.graph.SourceLocation;
import io.github.rohithv16.aem.analyser.core.model.graph.node.JavaClassNode;
import io.github.rohithv16.aem.analyser.core.model.graph.node.OSGiComponentNode;
import io.github.rohithv16.aem.analyser.core.model.graph.node.OSGiConfigNode;
import io.github.rohithv16.aem.analyser.core.model.graph.node.SlingModelNode;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.impl.AemDup001Rule;
import io.github.rohithv16.aem.analyser.core.rules.impl.AemDup002Rule;
import io.github.rohithv16.aem.analyser.core.rules.impl.AemDup003Rule;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DuplicateRulesTest {

    private final Path root = Path.of("/mock/project");

    @Test
    void testAemDup001_conflictingServletPaths() {
        OSGiComponentNode s1 = new OSGiComponentNode(
                "com.example.ServletA", "com.example.ServletA", JavaClassNode.Kind.CLASS,
                Collections.emptySet(), "org.apache.sling.api.servlets.SlingSafeMethodsServlet",
                Collections.emptySet(), root.resolve("ServletA.java"),
                new SourceLocation(root.resolve("ServletA.java"), 10, 1),
                List.of(), OSGiComponentNode.ConfigurationPolicy.OPTIONAL,
                false, false, Set.of("javax.servlet.Servlet"),
                Map.of(), null, Set.of("sling.servlet.paths=/bin/my/endpoint")
        );

        OSGiComponentNode s2 = new OSGiComponentNode(
                "com.example.ServletB", "com.example.ServletB", JavaClassNode.Kind.CLASS,
                Collections.emptySet(), "org.apache.sling.api.servlets.SlingSafeMethodsServlet",
                Collections.emptySet(), root.resolve("ServletB.java"),
                new SourceLocation(root.resolve("ServletB.java"), 15, 1),
                List.of(), OSGiComponentNode.ConfigurationPolicy.OPTIONAL,
                false, false, Set.of("javax.servlet.Servlet"),
                Map.of(), null, Set.of("sling.servlet.paths=/bin/my/endpoint")
        );

        ReferenceGraphBuilder.GraphBuildResult buildResult = new ReferenceGraphBuilder.GraphBuildResult(
                new ReferenceGraph(), Collections.emptySet(), Collections.emptySet(),
                Map.of("com.example.ServletA", s1, "com.example.ServletB", s2),
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                List.of(), null
        );

        RuleContext ctx = new RuleContext(buildResult.graph(), buildResult, Collections.emptySet(), null, Collections.emptySet(), root);
        AemDup001Rule rule = new AemDup001Rule();
        List<Violation> violations = rule.evaluate(ctx);

        assertEquals(1, violations.size());
        assertEquals("AEM-DUP-001", violations.get(0).ruleId());
        assertTrue(violations.get(0).message().contains("/bin/my/endpoint"));
    }

    @Test
    void testAemDup001_selectorSetsThatIntersectCollide() {
        // Sling treats selectors as alternatives: {a,b} and {b} both serve resourceType.b.html.
        List<Violation> violations = evaluateDup001(List.of(
                servlet("com.example.WideSelector", 10, Set.of(
                        "sling.servlet.resourceTypes=acme/components/text",
                        "sling.servlet.selectors={a,b}",
                        "sling.servlet.extensions=html")),
                servlet("com.example.NarrowSelector", 20, Set.of(
                        "sling.servlet.resourceTypes=acme/components/text",
                        "sling.servlet.selectors=b",
                        "sling.servlet.extensions=html"))));

        assertEquals(1, violations.size(), () -> "An intersecting selector set is a conflict: " + violations);
        assertEquals("DUPLICATE_RESOURCE_TYPE_SERVLET", violations.get(0).subtype());
        assertTrue(violations.get(0).message().contains("shared selector(s) 'b'"),
                () -> "The message must name the shared selector: " + violations.get(0).message());
    }

    @Test
    void testAemDup001_rankingDifferenceResolvesTheResourceTypeCollision() {
        // A higher service.ranking resolves the shadowing, so the pair is not a finding.
        List<Violation> violations = evaluateDup001(List.of(
                servlet("com.example.RankedWide", 10, Set.of(
                        "sling.servlet.resourceTypes=acme/components/text",
                        "sling.servlet.selectors={a,b}",
                        "sling.servlet.extensions=html",
                        "service.ranking=10")),
                servlet("com.example.RankedNarrow", 20, Set.of(
                        "sling.servlet.resourceTypes=acme/components/text",
                        "sling.servlet.selectors=b",
                        "sling.servlet.extensions=html"))));

        assertTrue(violations.isEmpty(),
                () -> "A ranking difference resolves the collision: " + violations);
    }

    @Test
    void testAemDup001_pathConflictPairingRespectsServiceRanking() {
        // Rankings 10 / 0 / 10 on one path: only the two rank-10 servlets shadow each other, because
        // Sling resolves the path by ranking. The rank-0 servlet is not shadowed by anything.
        List<Violation> violations = evaluateDup001(List.of(
                servlet("com.example.RankTenA", 10, Set.of(
                        "sling.servlet.paths=/bin/acme/data",
                        "service.ranking=10")),
                servlet("com.example.RankZeroB", 20, Set.of(
                        "sling.servlet.paths=/bin/acme/data",
                        "service.ranking=0")),
                servlet("com.example.RankTenC", 30, Set.of(
                        "sling.servlet.paths=/bin/acme/data",
                        "service.ranking=10"))));

        assertEquals(1, violations.size(), () -> "Only the equal-ranking pair collides: " + violations);
        Violation violation = violations.get(0);
        assertEquals("DUPLICATE_SERVLET_PATH", violation.subtype());
        assertEquals("RankTenC.java", Path.of(violation.filePath()).getFileName().toString(),
                () -> "The report must point at the second rank-10 servlet: " + violation.filePath());
        assertTrue(violation.message().contains("'com.example.RankTenA'"),
                () -> "The peer must be the other rank-10 servlet: " + violation.message());
        assertTrue(violation.message().contains("identical service.ranking (10)."),
                () -> "The named ranking must be the shared one: " + violation.message());
        assertEquals(1, violation.relatedLocations().size());
        assertTrue(violation.relatedLocations().get(0).filePath().endsWith("RankTenA.java"),
                () -> "The related location must be the rank-10 peer: "
                        + violation.relatedLocations().get(0).filePath());
    }

    @Test
    void testAemDup001_rankedOverrideDoesNotConflictWithTheDefaultRanking() {
        // A ranked override (service.ranking=10) beside a default-ranked servlet is a legitimate,
        // unambiguous registration: Sling picks the higher ranking and there is nothing to fix.
        List<Violation> violations = evaluateDup001(List.of(
                servlet("com.example.RankedOverride", 10, Set.of(
                        "sling.servlet.paths=/bin/acme/data",
                        "service.ranking=10")),
                servlet("com.example.DefaultRank", 20, Set.of(
                        "sling.servlet.paths=/bin/acme/data"))));

        assertTrue(violations.isEmpty(),
                () -> "A ranking difference resolves the path conflict: " + violations);
    }

    @Test
    void testAemDup001_defaultSelectorDoesNotCollideWithNamedSelector() {
        // An omitted selector list is Sling's registration without a selector segment, not a wildcard:
        // ServletResourceProviderFactory.addByType maps an empty list to a single null entry that adds
        // no selector to the mounted path, so it only serves selector-less requests.
        List<Violation> violations = evaluateDup001(List.of(
                servlet("com.example.DefaultSelector", 10, Set.of(
                        "sling.servlet.resourceTypes=acme/components/text",
                        "sling.servlet.extensions=html")),
                servlet("com.example.NamedSelector", 20, Set.of(
                        "sling.servlet.resourceTypes=acme/components/text",
                        "sling.servlet.selectors=b",
                        "sling.servlet.extensions=html"))));

        assertTrue(violations.isEmpty(),
                () -> "The default selector does not overlap a named selector: " + violations);
    }

    @Test
    void testAemDup001_omittedMethodsDefaultToGetAndHead() {
        // An absent sling.servlet.methods binds GET and HEAD, so it collides with an explicit GET.
        List<Violation> violations = evaluateDup001(List.of(
                servlet("com.example.ExplicitGet", 10, "org.apache.sling.api.servlets.SlingSafeMethodsServlet",
                        Set.of("sling.servlet.resourceTypes=acme/components/text",
                                "sling.servlet.selectors=print",
                                "sling.servlet.extensions=html",
                                "sling.servlet.methods=GET")),
                servlet("com.example.DefaultMethods", 20, "org.apache.sling.api.servlets.SlingSafeMethodsServlet",
                        Set.of("sling.servlet.resourceTypes=acme/components/text",
                                "sling.servlet.selectors=print",
                                "sling.servlet.extensions=html"))));

        assertEquals(1, violations.size(), () -> "An omitted methods list defaults to GET: " + violations);
        assertEquals("DUPLICATE_RESOURCE_TYPE_SERVLET", violations.get(0).subtype());
        assertTrue(violations.get(0).message().contains("method(s) 'GET'"),
                () -> "The message must name the shared method: " + violations.get(0).message());
    }

    @Test
    void testAemDup001_allMethodsServletDoesNotWidenTheRegistration() {
        // Sling takes the methods default "regardless of which methods are actually implemented/handled
        // by the servlet": extending SlingAllMethodsServlet registers nothing extra. A POST-only
        // registration therefore shares no method with the GET/HEAD default.
        List<Violation> violations = evaluateDup001(List.of(
                servlet("com.example.PostOnly", 10, "org.apache.sling.api.servlets.SlingAllMethodsServlet",
                        Set.of("sling.servlet.resourceTypes=acme/components/text",
                                "sling.servlet.selectors=print",
                                "sling.servlet.extensions=html",
                                "sling.servlet.methods=POST")),
                servlet("com.example.DefaultMethods", 20, "org.apache.sling.api.servlets.SlingSafeMethodsServlet",
                        Set.of("sling.servlet.resourceTypes=acme/components/text",
                                "sling.servlet.selectors=print",
                                "sling.servlet.extensions=html"))));

        assertTrue(violations.isEmpty(),
                () -> "POST does not overlap the GET/HEAD default: " + violations);
    }

    @Test
    void testAemDup001_wildcardMethodsCoverDeclaredMethods() {
        // sling.servlet.methods=* is the one value that binds every method, so it overlaps POST.
        List<Violation> violations = evaluateDup001(List.of(
                servlet("com.example.AnyMethod", 10, "org.apache.sling.api.servlets.SlingSafeMethodsServlet",
                        Set.of("sling.servlet.resourceTypes=acme/components/text",
                                "sling.servlet.selectors=print",
                                "sling.servlet.extensions=html",
                                "sling.servlet.methods=*")),
                servlet("com.example.PostOnly", 20, "org.apache.sling.api.servlets.SlingSafeMethodsServlet",
                        Set.of("sling.servlet.resourceTypes=acme/components/text",
                                "sling.servlet.selectors=print",
                                "sling.servlet.extensions=html",
                                "sling.servlet.methods=POST"))));

        assertEquals(1, violations.size(), () -> "A wildcard registration claims POST too: " + violations);
        assertTrue(violations.get(0).message().contains("method(s) 'POST'"),
                () -> "The message must name the declared method: " + violations.get(0).message());
    }

    @Test
    void testAemDup001_methodSetsThatIntersectCollide() {
        List<Violation> violations = evaluateDup001(List.of(
                servlet("com.example.GetOnly", 10, Set.of(
                        "sling.servlet.resourceTypes=acme/components/text",
                        "sling.servlet.selectors=b",
                        "sling.servlet.extensions=html",
                        "sling.servlet.methods=GET")),
                servlet("com.example.GetAndPost", 20, Set.of(
                        "sling.servlet.resourceTypes=acme/components/text",
                        "sling.servlet.selectors=b",
                        "sling.servlet.extensions=html",
                        "sling.servlet.methods={GET,POST}"))));

        assertEquals(1, violations.size(), () -> "GET is claimed twice: " + violations);
        assertTrue(violations.get(0).message().contains("method(s) 'GET'"),
                () -> "The message must name the shared method: " + violations.get(0).message());
    }

    private OSGiComponentNode servlet(String fqn, int line, Set<String> properties) {
        return servlet(fqn, line, "org.apache.sling.api.servlets.SlingSafeMethodsServlet", properties);
    }

    private OSGiComponentNode servlet(String fqn, int line, String superClass, Set<String> properties) {
        Path file = root.resolve(fqn.substring(fqn.lastIndexOf('.') + 1) + ".java");
        return new OSGiComponentNode(
                fqn, fqn, JavaClassNode.Kind.CLASS,
                Collections.emptySet(), superClass,
                Collections.emptySet(), file,
                new SourceLocation(file, line, 1),
                List.of(), OSGiComponentNode.ConfigurationPolicy.OPTIONAL,
                false, false, Set.of("javax.servlet.Servlet"),
                Map.of(), null, properties
        );
    }

    private List<Violation> evaluateDup001(List<OSGiComponentNode> servlets) {
        java.util.Map<String, OSGiComponentNode> byFqn = new java.util.LinkedHashMap<>();
        servlets.forEach(node -> byFqn.put(node.getComponentClassFqn(), node));
        ReferenceGraphBuilder.GraphBuildResult buildResult = new ReferenceGraphBuilder.GraphBuildResult(
                new ReferenceGraph(), Collections.emptySet(), Collections.emptySet(),
                byFqn, Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                List.of(), null
        );
        RuleContext ctx = new RuleContext(buildResult.graph(), buildResult, Collections.emptySet(), null,
                Collections.emptySet(), root);
        return new AemDup001Rule().evaluate(ctx);
    }

    @Test
    void testAemDup002_duplicateOsgiConfig() {
        OSGiConfigNode c1 = new OSGiConfigNode(
                "cfg1", root.resolve("config/my.service~first.cfg.json"),
                new SourceLocation(root.resolve("config/my.service~first.cfg.json"), 1, 1),
                "my.service", "first", true, Set.of("author"), ConfigFormat.CFG_JSON
        );

        OSGiConfigNode c2 = new OSGiConfigNode(
                "cfg2", root.resolve("config/my.service~first.cfg.json"),
                new SourceLocation(root.resolve("config.author/my.service~first.cfg.json"), 1, 1),
                "my.service", "first", true, Set.of("author"), ConfigFormat.CFG_JSON
        );

        ReferenceGraphBuilder.GraphBuildResult buildResult = new ReferenceGraphBuilder.GraphBuildResult(
                new ReferenceGraph(), Collections.emptySet(), Collections.emptySet(),
                Collections.emptyMap(), Map.of("c1", c1, "c2", c2),
                Collections.emptyMap(), Collections.emptyMap(), List.of(), null
        );

        RuleContext ctx = new RuleContext(buildResult.graph(), buildResult, Collections.emptySet(), null, Collections.emptySet(), root);
        AemDup002Rule rule = new AemDup002Rule();
        List<Violation> violations = rule.evaluate(ctx);

        assertEquals(1, violations.size());
        assertEquals("AEM-DUP-002", violations.get(0).ruleId());
        assertTrue(violations.get(0).message().contains("my.service"));
    }

    @Test
    void testAemDup002_primaryLocationIsIndependentOfDiscoveryOrder() {
        OSGiConfigNode json = new OSGiConfigNode(
                "json", root.resolve("config/com.example.Service.cfg.json"),
                new SourceLocation(root.resolve("config/com.example.Service.cfg.json"), 1, 1),
                "com.example.Service", null, false, Set.of(), ConfigFormat.CFG_JSON
        );
        OSGiConfigNode config = new OSGiConfigNode(
                "config", root.resolve("config/com.example.Service.config"),
                new SourceLocation(root.resolve("config/com.example.Service.config"), 1, 1),
                "com.example.Service", null, false, Set.of(), ConfigFormat.PROPERTIES
        );

        String forward = primaryPath(List.of(json, config));
        String reverse = primaryPath(List.of(config, json));

        assertEquals(forward, reverse,
                () -> "Duplicate OSGi config reporting must not depend on discovery order");
        assertEquals("config/com.example.Service.config", forward);
    }

    private String primaryPath(List<OSGiConfigNode> configs) {
        java.util.Map<String, OSGiConfigNode> byId = new java.util.LinkedHashMap<>();
        configs.forEach(config -> byId.put(config.getId(), config));
        ReferenceGraphBuilder.GraphBuildResult buildResult = new ReferenceGraphBuilder.GraphBuildResult(
                new ReferenceGraph(), Collections.emptySet(), Collections.emptySet(),
                Collections.emptyMap(), byId,
                Collections.emptyMap(), Collections.emptyMap(), List.of(), null
        );
        RuleContext ctx = new RuleContext(buildResult.graph(), buildResult, Collections.emptySet(), null,
                Collections.emptySet(), root);
        List<Violation> violations = new AemDup002Rule().evaluate(ctx);
        assertEquals(1, violations.size());
        return violations.get(0).filePath();
    }

    @Test
    void testAemDup003_duplicateSlingModel() {
        SlingModelNode m1 = new SlingModelNode(
                "com.example.HeaderA", Collections.emptySet(), null,
                Set.of("com.example.Header"), root.resolve("HeaderA.java"),
                new SourceLocation(root.resolve("HeaderA.java"), 1, 1),
                Set.of("org.apache.sling.api.resource.Resource"),
                Set.of("com.example.Header"), "my/cmp/header",
                SlingModelNode.DefaultInjectionStrategy.OPTIONAL, Collections.emptySet()
        );

        SlingModelNode m2 = new SlingModelNode(
                "com.example.HeaderB", Collections.emptySet(), null,
                Set.of("com.example.Header"), root.resolve("HeaderB.java"),
                new SourceLocation(root.resolve("HeaderB.java"), 1, 1),
                Set.of("org.apache.sling.api.resource.Resource"),
                Set.of("com.example.Header"), "my/cmp/header",
                SlingModelNode.DefaultInjectionStrategy.OPTIONAL, Collections.emptySet()
        );

        ReferenceGraphBuilder.GraphBuildResult buildResult = new ReferenceGraphBuilder.GraphBuildResult(
                new ReferenceGraph(), Collections.emptySet(), Collections.emptySet(),
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                Map.of("m1", m1, "m2", m2), List.of(), null
        );

        RuleContext ctx = new RuleContext(buildResult.graph(), buildResult, Collections.emptySet(), null, Collections.emptySet(), root);
        AemDup003Rule rule = new AemDup003Rule();
        List<Violation> violations = rule.evaluate(ctx);

        assertEquals(1, violations.size());
        assertEquals("AEM-DUP-003", violations.get(0).ruleId());
        assertTrue(violations.get(0).message().contains("my/cmp/header"));
    }
}
