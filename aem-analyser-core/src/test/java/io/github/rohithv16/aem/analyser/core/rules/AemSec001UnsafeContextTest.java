package io.github.rohithv16.aem.analyser.core.rules;

import io.github.rohithv16.aem.analyser.core.discovery.HtlScanner;
import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraph;
import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraphBuilder;
import io.github.rohithv16.aem.analyser.core.model.htl.HtlUnsafeContextFinding;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.impl.AemSec001Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The matched pair for AEM-SEC-001's two production idioms.
 *
 * <p>A real AEM project (886 Java files, 529 HTL templates) produced nine {@code context='unsafe'}
 * findings; five of them were templates that ship in every build and cannot be "fixed": a
 * {@code data-sly-element} name and three JSON-LD blocks. The rule's remediation ("use a safer
 * context") describes no possible change for either, because HTL has no context for an element
 * name or for JSON. The remaining four — {@code <script src>}, a JavaScript body and a {@code
 * <meta content>} attribute — are real sinks and must keep firing.
 *
 * <p>Every test drives the real {@link HtlScanner} over a written template so the line/column of
 * each finding is exactly what a scan of a project produces.
 */
class AemSec001UnsafeContextTest {

    private static List<Violation> analyse(Path template) throws IOException {
        List<HtlUnsafeContextFinding> findings = new ArrayList<>();
        new HtlScanner().scanFile(template, new ArrayList<>(), findings);

        ReferenceGraphBuilder.GraphBuildResult buildResult = new ReferenceGraphBuilder.GraphBuildResult(
                new ReferenceGraph(), Collections.emptySet(), Collections.emptySet(),
                Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), Collections.emptyMap(), List.of(), List.of(), List.of(), List.of(),
                null);
        RuleContext context = new RuleContext(new ReferenceGraph(), buildResult, Set.of(), null, Set.of(),
                template.getParent(), List.of(), List.of(), findings);
        return new AemSec001Rule().evaluate(context);
    }

    private static Path write(Path dir, String name, String content) throws IOException {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    /** Element names and JSON-LD bodies are not output text: neither can inject markup. */
    @Test
    void elementNameAndJsonLdBodyAreNotSinks(@TempDir Path dir) throws IOException {
        Path template = write(dir, "components/hero/hero.html", """
                <div data-sly-element="${item.element.name @ context='unsafe'}">head</div>
                <script type="application/ld+json">
                ${schemaModel.schemaJson @ context='unsafe'}
                </script>
                <script type="application/ld+json"
                        data-sly-test="${model.hasSchema}">${orgModel.json @ context='unsafe'}</script>
                """);

        List<Violation> violations = analyse(template);

        assertEquals(List.of(), violations, "element names and JSON-LD bodies are not XSS sinks");
    }

    /** The control: the same option in a real sink must still be an ERROR. */
    @Test
    void scriptSourceScriptBodyAndAttributeStillFire(@TempDir Path dir) throws IOException {
        Path template = write(dir, "components/embed/embed.html", """
                <script src="${model.scriptSrc @ context='unsafe'}"></script>
                <script>MktoForms2.loadForm("${model.baseUrl @ context='unsafe'}");</script>
                <meta class="elastic" content="${content @ context='unsafe'}"/>
                """);

        List<Violation> violations = analyse(template);

        assertEquals(3, violations.size(), "src, a JavaScript body and an attribute are real sinks");
    }

    /** A JSON-LD block that is not a single expression must not be waved through. */
    @Test
    void jsonLdBlockWithSurroundingDataStillFires(@TempDir Path dir) throws IOException {
        Path template = write(dir, "components/hero/partial.html", """
                <script type="application/ld+json">{"@type":"Thing"}
                ${model.extra @ context='unsafe'}
                </script>
                """);

        List<Violation> violations = analyse(template);

        assertEquals(1, violations.size(),
                "an expression appended to literal JSON-LD data is still emitted unsafely");
    }
}
