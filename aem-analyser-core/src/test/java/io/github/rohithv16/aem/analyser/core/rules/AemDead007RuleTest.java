package io.github.rohithv16.aem.analyser.core.rules;

import io.github.rohithv16.aem.analyser.core.discovery.HtlScanner;
import io.github.rohithv16.aem.analyser.core.discovery.JcrComponentScanner;
import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraph;
import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraphBuilder;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.impl.AemDead007Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AEM-DEAD-007 fixture from the rule issue: {@code a -> b -> a} is one cycle, {@code c} includes a
 * missing template, and a dynamic include is invisible to static analysis. Exactly two warnings.
 */
class AemDead007RuleTest {

    @TempDir
    Path root;

    @Test
    void cycleAndMissingIncludeAreReportedExactlyOnce() throws Exception {
        Path inc = root.resolve("ui.apps/src/main/content/jcr_root/apps/acme/components/zzprobe/inc");
        Files.createDirectories(inc);
        Files.writeString(inc.resolve("a.html"), "<sly data-sly-include=\"b.html\"/>\n");
        Files.writeString(inc.resolve("b.html"), "<sly data-sly-include=\"a.html\"/>\n");
        Files.writeString(inc.resolve("c.html"), "<sly data-sly-include=\"missing.html\"/>\n");
        Files.writeString(inc.resolve("d.html"),
                "<sly data-sly-include=\"${model.tpl}\"/>\n");

        List<Violation> violations = evaluate();

        assertEquals(2, violations.size(), () -> "Expected one cycle and one missing include: " + violations);
        Set<String> subtypes = violations.stream().map(Violation::subtype).collect(Collectors.toSet());
        assertEquals(Set.of("HTL_INCLUDE_CYCLE", "BROKEN_HTL_INCLUDE"), subtypes);
        assertEquals(1, violations.stream().filter(v -> v.subtype().equals("HTL_INCLUDE_CYCLE")).count());
        assertEquals(1, violations.stream().filter(v -> v.subtype().equals("BROKEN_HTL_INCLUDE")).count());
        assertTrue(violations.stream().anyMatch(v -> v.filePath().endsWith("c.html")),
                () -> "The missing include must be reported where it is included: " + violations);
    }

    @Test
    void resolvingIncludesAndAbsoluteLibTargetsAreSilent() throws Exception {
        Path inc = root.resolve("ui.apps/src/main/content/jcr_root/apps/acme/components/card");
        Files.createDirectories(inc);
        Files.writeString(inc.resolve("card.html"), """
                <sly data-sly-include="card-details.html"/>
                <sly data-sly-include="/libs/core/wcm/components/text/v2/text/text.html"/>
                """);
        Files.writeString(inc.resolve("card-details.html"), "<p>details</p>\n");

        assertTrue(evaluate().isEmpty(),
                "An existing sibling include and a /libs target must not be reported");
    }

    @Test
    void selfIncludeIsASingleCycle() throws Exception {
        Path inc = root.resolve("ui.apps/src/main/content/jcr_root/apps/acme/components/loop");
        Files.createDirectories(inc);
        Files.writeString(inc.resolve("self.html"), "<sly data-sly-include=\"self.html\"/>\n");

        List<Violation> violations = evaluate();

        assertEquals(1, violations.size(), () -> "A self-include is one cycle edge: " + violations);
        assertEquals("HTL_INCLUDE_CYCLE", violations.get(0).subtype());
    }

    /**
     * Sling resolves a relative include on the search path of the current component, which walks
     * {@code sling:resourceSuperType}. A fragment only an ancestor ships must stay silent; a
     * fragment no shipped ancestor has, and a chain that leaves the tree, must be judged as before.
     */
    @Test
    void includesThatExistOnlyOnTheResourceSuperTypeAreSilent() throws Exception {
        Path components = root.resolve("ui.apps/src/main/content/jcr_root/apps/acme/components");

        // Inherited fragment: card includes a file only base-card ships.
        Path baseCard = components.resolve("base-card");
        Files.createDirectories(baseCard);
        Files.writeString(baseCard.resolve(".content.xml"), componentXml(null));
        Files.writeString(baseCard.resolve("card.body.html"), "<p>${properties.text}</p>\n");

        Path card = components.resolve("card");
        Files.createDirectories(card);
        Files.writeString(card.resolve(".content.xml"), componentXml("acme/components/base-card"));
        Files.writeString(card.resolve("card.html"), """
                <sly data-sly-include="card.body.html"></sly>
                <sly data-sly-include="card.teaser.html"></sly>
                """);

        // Same inheritance written with the repository mount: /apps/acme/components/base-card.
        Path teaser = components.resolve("teaser");
        Files.createDirectories(teaser);
        Files.writeString(teaser.resolve(".content.xml"), componentXml("/apps/acme/components/base-card"));
        Files.writeString(teaser.resolve("teaser.html"),
                "<sly data-sly-include=\"card.body.html\"></sly>\n");

        // Supertype the project does not ship: Sling finds the fragment in /libs, so no finding.
        Path page = components.resolve("page");
        Files.createDirectories(page);
        Files.writeString(page.resolve(".content.xml"), componentXml("core/wcm/components/page/v3/page"));
        Files.writeString(page.resolve("page.html"), """
                <sly data-sly-include="head.links.html"></sly>
                <sly data-sly-include="body.html"></sly>
                """);

        // No supertype at all: the old directory-only behaviour must still report the miss.
        Path plain = components.resolve("plain");
        Files.createDirectories(plain);
        Files.writeString(plain.resolve(".content.xml"), componentXml(null));
        Files.writeString(plain.resolve("plain.html"),
                "<sly data-sly-include=\"plain.gone.html\"></sly>\n");

        List<Violation> violations = evaluate();

        assertEquals(2, violations.size(),
                () -> "Only the fragments genuinely missing from every shipped ancestor may be reported: "
                        + violations);
        assertTrue(violations.stream().allMatch(v -> v.subtype().equals("BROKEN_HTL_INCLUDE")),
                () -> "Both findings are broken includes: " + violations);
        assertTrue(violations.stream().anyMatch(v -> v.filePath().endsWith("card.html")),
                () -> "card.teaser.html has no ancestor and must still be reported: " + violations);
        assertTrue(violations.stream().anyMatch(v -> v.filePath().endsWith("plain.html")),
                () -> "A component with no supertype keeps the directory-only policy: " + violations);
        assertTrue(violations.stream().noneMatch(v -> v.filePath().endsWith("teaser.html")),
                () -> "The /apps/ form of a supertype must resolve to the same component: " + violations);
        assertTrue(violations.stream().noneMatch(v -> v.filePath().endsWith("page.html")),
                () -> "An include resolvable from a core supertype is not broken: " + violations);
    }

    private static String componentXml(String resourceSuperType) {
        String superType = resourceSuperType == null
                ? ""
                : "    sling:resourceSuperType=\"" + resourceSuperType + "\"\n";
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <jcr:root xmlns:cq="http://www.day.com/jcr/cq/1.0"
                    xmlns:jcr="http://www.jcp.org/jcr/1.0"
                    xmlns:sling="http://sling.apache.org/jcr/sling/1.0"
                    jcr:primaryType="cq:Component"
                """ + superType + "/>\n";
    }

    private List<Violation> evaluate() {
        HtlScanner.HtlScanResult scan = new HtlScanner().scan(root);
        ReferenceGraph graph = new ReferenceGraph();
        ReferenceGraphBuilder.GraphBuildResult buildResult = new ReferenceGraphBuilder.GraphBuildResult(
                graph, Collections.emptySet(), Collections.emptySet(),
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), List.of(), List.of(), null);
        RuleContext context = new RuleContext(graph, buildResult, Collections.emptySet(), null,
                Collections.emptySet(), root, scan.usages(), new JcrComponentScanner().scanDirectory(root),
                scan.unsafeContexts(), List.of(), scan.includes(), scan.resources());
        return new AemDead007Rule().evaluate(context);
    }
}
