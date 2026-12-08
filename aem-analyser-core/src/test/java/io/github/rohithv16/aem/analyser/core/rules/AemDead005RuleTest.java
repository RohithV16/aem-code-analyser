package io.github.rohithv16.aem.analyser.core.rules;

import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraph;
import io.github.rohithv16.aem.analyser.core.graph.ReferenceGraphBuilder;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.impl.AemDead005Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AEM-DEAD-005 must decide a reference on category boundaries: a clientlib category is used when a
 * template loads it by name, never because its name happens to appear inside a longer one.
 */
class AemDead005RuleTest {

    @TempDir
    Path root;

    @Test
    void categoryNamedAsPrefixOfACssClassIsStillOrphaned() throws IOException {
        clientlib("clientlib-site", "site");
        template("components/hero/hero.html", "<div class=\"site-header\">Welcome</div>");

        assertEquals(List.of("site"), orphanedCategories(),
                "A CSS class that merely contains the category must not keep it alive");
    }

    @Test
    void longerLoadedCategoryDoesNotKeepTheShorterOneAlive() throws IOException {
        clientlib("clientlib-site", "site");
        clientlib("clientlib-site-wide", "site-wide");
        template("components/hero/hero.html",
                "<sly data-sly-call=\"${clientLib.css @ categories='site-wide'}\"/>");

        assertEquals(List.of("site"), orphanedCategories(),
                "Loading 'site-wide' must not count as a reference to 'site'");
    }

    @Test
    void realClientlibCallMarksEveryCategoryOfTheList() throws IOException {
        clientlib("clientlib-site", "site,site-header");
        template("components/hero/hero.html",
                "<sly data-sly-call=\"${clientLib.css @ categories='site,site-header'}\"/>");

        assertTrue(orphanedCategories().isEmpty(),
                () -> "A comma-separated load lists both categories: " + orphanedCategories());
    }

    @Test
    void legacyJspIncludeClientLibCounts() throws IOException {
        clientlib("clientlib-site", "site");
        template("components/hero/hero.jsp",
                "<cq:includeClientLib categories=\"site\"/>");

        assertTrue(orphanedCategories().isEmpty(),
                () -> "cq:includeClientLib loads the category: " + orphanedCategories());
    }

    @Test
    void arrayFormOfTheCategoriesArgumentCounts() throws IOException {
        clientlib("clientlib-site", "site");
        clientlib("clientlib-main", "main");
        template("components/hero/hero.html",
                "<sly data-sly-call=\"${clientLib.js @ categories=['site','main']}\"/>");

        assertTrue(orphanedCategories().isEmpty(),
                () -> "HTL accepts an array of categories: " + orphanedCategories());
    }

    @Test
    void anotherClientlibDependencyCounts() throws IOException {
        clientlib("clientlib-site", "site");
        clientlib("clientlib-page", "page", "dependencies=\"[site]\"");
        template("components/hero/hero.html",
                "<sly data-sly-call=\"${clientLib.css @ categories='page'}\"/>");

        assertTrue(orphanedCategories().isEmpty(),
                () -> "A dependencies entry is a reference: " + orphanedCategories());
    }

    @Test
    void pagePolicyClientlibsCounts() throws IOException {
        clientlib("clientlib-site", "site");
        policy("conf/acme/settings/wcm/policies/.content.xml",
                "clientlibs=\"[acme.dependencies,site]\" clientlibsJsHead=\"site\"");

        assertTrue(orphanedCategories().isEmpty(),
                () -> "A page policy clientlibs entry is a reference: " + orphanedCategories());
    }

    @Test
    void pagePolicyLongerCategoryDoesNotKeepTheShorterOneAlive() throws IOException {
        clientlib("clientlib-site", "site");
        policy("conf/acme/settings/wcm/policies/.content.xml", "clientlibs=\"[site-wide]\"");

        assertEquals(List.of("site"), orphanedCategories(),
                "A policy list entry is compared whole, like a template load");
    }

    /**
     * The Author editor-hook idiom: a project label riding on a platform category that AEM loads on
     * every edit session. The bundle renders, so neither category is dead; reporting the alias told
     * the project to delete assets the editor is already loading.
     */
    @Test
    void categoryLoadedAlongsideAPlatformCategoryIsNotOrphaned() throws IOException {
        clientlib("clientlib-editor-hook", "acme.separator.editor.hook,cq.authoring.editor.hook");

        assertEquals(List.of(), orphanedCategories(),
                "a clientlib AEM loads through its platform category is not dead code");
    }

    /** The control: without the platform category the same clientlib is genuinely orphaned. */
    @Test
    void categoryWithoutAPlatformSiblingIsStillOrphaned() throws IOException {
        clientlib("clientlib-editor-hook", "acme.separator.editor.hook");

        assertEquals(List.of("acme.separator.editor.hook"), orphanedCategories());
    }

    /** The control: a template load keeps an alias alive even when no platform category is declared. */
    @Test
    void categoryLoadedByATemplateIsNotOrphanedEvenWithoutPlatformSibling() throws IOException {
        clientlib("clientlib-editor-hook", "acme.separator.editor.hook,acme.separator.runtime");
        template("components/separator/separator.html",
                "<sly data-sly-call=\"${clientLib.css @ categories='acme.separator.runtime'}\"/>");

        assertEquals(List.of(), orphanedCategories(),
                "one loaded category keeps the whole client library on the page");
    }

    private void policy(String relative, String attributes) throws IOException {
        Path file = root.resolve("ui.content/src/main/content/jcr_root").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <?xml version="1.0" encoding="UTF-8"?>
                <jcr:root xmlns:jcr="http://www.jcp.org/jcr/1.0" jcr:primaryType="nt:unstructured">
                  <policy jcr:primaryType="nt:unstructured" %s/>
                </jcr:root>
                """.formatted(attributes));
    }

    private void clientlib(String folder, String categories) throws IOException {
        clientlib(folder, categories, "");
    }

    private void clientlib(String folder, String categories, String extraAttributes) throws IOException {
        Path file = root.resolve("ui.apps/src/main/content/jcr_root/apps/acme/clientlibs")
                .resolve(folder).resolve(".content.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <?xml version="1.0" encoding="UTF-8"?>
                <jcr:root xmlns:jcr="http://www.jcp.org/jcr/1.0" jcr:primaryType="cq:ClientLibraryFolder"
                          categories="[%s]" %s/>
                """.formatted(categories, extraAttributes));
    }

    private void template(String relative, String content) throws IOException {
        Path file = root.resolve("ui.apps/src/main/content/jcr_root/apps/acme").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<String> orphanedCategories() {
        ReferenceGraphBuilder.GraphBuildResult buildResult = new ReferenceGraphBuilder.GraphBuildResult(
                new ReferenceGraph(), Collections.emptySet(), Collections.emptySet(),
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), List.of(), null);
        RuleContext context = new RuleContext(new ReferenceGraph(), buildResult,
                Collections.emptySet(), null, Collections.emptySet(), root,
                List.of(), List.of(), List.of(), List.of());
        List<Violation> violations = new AemDead005Rule().evaluate(context);
        return violations.stream()
                .map(Violation::targetPid)
                .filter(java.util.Objects::nonNull)
                .sorted()
                .collect(Collectors.toList());
    }
}
