package io.github.rohithv16.aem.analyser.core.rules.impl;

import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.RuleContext;
import io.github.rohithv16.aem.analyser.core.rules.RuleEvaluator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AEM-DEAD-005: client library categories that no template or other clientlib references.
 *
 * <p>A reference is a real clientlib load, never a textual occurrence: the rule reads the
 * {@code categories} argument of {@code data-sly-call} / {@code data-sly-use} clientlib calls and of
 * legacy {@code cq:includeClientLib} JSP tags, plus the {@code dependencies}/{@code embed} lists of
 * other client library definitions. Each list entry is compared as a whole token, so the orphaned
 * category {@code site} is not kept alive by a page that mentions {@code site-header} — either in a
 * CSS class or by loading a longer category.
 *
 * <p>Only files that can load a client library are read: {@code .html}/{@code .jsp} templates for a
 * {@code categories} argument, and content XML for the page-policy {@code clientlibs} property. A
 * {@code .js} file, a free-text comment or a component {@code .content.xml} cannot issue a clientlib
 * call, and scanning them as free text was what turned every coincidental substring into a reference.
 * Files are scanned one at a time (with a size cap) so large monorepos cannot exhaust the heap.
 *
 * <p>A client library is loaded when <em>any</em> of its categories is loaded, so a category is not
 * orphaned when it shares its {@code .content.xml} with a category that is. The editor-hook idiom
 * depends on exactly that: {@code categories="[site.separator.editor.hook,cq.authoring.editor.hook]"}
 * declares a project label <em>and</em> the platform category the Author editor loads on every page,
 * so the bundle ships and renders; the alias exists to find it in the console. Judging each category
 * in isolation reported such a client library as dead code whose only "fix" would be to delete
 * assets that the editor is loading.
 */
public final class AemDead005Rule implements RuleEvaluator {

    private static final Pattern CATEGORY_ATTR = Pattern.compile(
            "categories\\s*=\\s*\"?\\[([^\\]]*)\\]\"?");
    private static final Pattern DEPENDENCY_ATTR = Pattern.compile(
            "(?:dependencies|embed)\\s*=\\s*\"?\\[([^\\]]*)\\]\"?");
    /**
     * A clientlib load argument: {@code categories='site'} in HTL, {@code categories="a,b"} in a
     * {@code cq:includeClientLib} tag, and the array form {@code categories=['a','b']}. Anything
     * else on the page — class names, comments, content paths — is not a load and is never read.
     */
    private static final Pattern CATEGORY_ARGUMENT = Pattern.compile(
            "(?i)categories\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|\\[([^\\]]*)\\])");
    /**
     * The page-policy client library properties ({@code clientlibs}, {@code clientlibsJsHead}) that
     * AEM's Page component renders for a page. A clientlib listed only by a policy is still in use,
     * so it must keep counting as a reference — with whole tokens, like every other list here.
     */
    private static final Pattern POLICY_CLIENTLIBS = Pattern.compile(
            "(?i)clientlibs(?:jshead)?\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|\\[([^\\]]*)\\])");
    private static final Pattern TOKEN_SEPARATOR = Pattern.compile("[,\\s]+");
    private static final long MAX_SCAN_BYTES = 5L * 1024 * 1024;

    @Override
    public String getRuleId() {
        return RuleId.AEM_DEAD_005.id();
    }

    @Override
    public List<Violation> evaluate(RuleContext context) {
        Path root = context.projectRoot();
        if (root == null || !Files.isDirectory(root)) {
            return List.of();
        }

        // Pass 1: collect clientlibs and their declared categories (small).
        // Categories are aggregated to their FIRST defining file so an orphaned category is reported
        // once, not once per clientlib that happens to declare it.
        Map<String, Path> firstFileByCategory = new LinkedHashMap<>();
        Map<String, Set<Path>> filesByCategory = new LinkedHashMap<>();
        Map<Path, List<String>> categoriesByFile = new LinkedHashMap<>();
        Set<String> allCategories = new LinkedHashSet<>();
        Set<String> referenced = new LinkedHashSet<>();
        for (Path path : context.fileInventory().filesUnder(root, AemDead005Rule::isClientlibDefinition)) {
            List<String> declared = categories(path, CATEGORY_ATTR);
            categoriesByFile.put(path, declared);
            for (String category : declared) {
                firstFileByCategory.putIfAbsent(category, path);
                filesByCategory.computeIfAbsent(category, key -> new LinkedHashSet<>()).add(path);
                allCategories.add(category);
            }
            referenced.addAll(categories(path, DEPENDENCY_ATTR));
        }
        if (allCategories.isEmpty()) {
            return List.of();
        }

        // Pass 2: stream templates and content one file at a time and mark referenced categories
        // from the loads they can actually issue.
        for (Path path : context.fileInventory().filesUnder(root, AemDead005Rule::isTemplate)) {
            markReferences(path, CATEGORY_ARGUMENT, allCategories, referenced);
        }
        for (Path path : context.fileInventory().filesUnder(root, AemDead005Rule::isContentDefinition)) {
            markReferences(path, POLICY_CLIENTLIBS, allCategories, referenced);
        }

        // A clientlib whose own categories include a loaded (or platform) one ships its resources on
        // the page, so none of the categories it declares is dead — they are labels for assets that
        // are already being served.
        Set<Path> liveClientlibs = new LinkedHashSet<>();
        categoriesByFile.forEach((file, declared) -> {
            if (declared.stream().anyMatch(c -> isPlatformCategory(c) || referenced.contains(c))) {
                liveClientlibs.add(file);
            }
        });

        List<Violation> violations = new ArrayList<>();
        for (Map.Entry<String, Path> entry : firstFileByCategory.entrySet()) {
            String category = entry.getKey();
            if (isPlatformCategory(category) || referenced.contains(category)) {
                continue;
            }
            if (filesByCategory.getOrDefault(category, Set.of()).stream().anyMatch(liveClientlibs::contains)) {
                continue;
            }
            violations.add(new Violation(
                    RuleId.AEM_DEAD_005.id(),
                    RuleId.AEM_DEAD_005.defaultLevel(),
                    "ORPHANED_CLIENTLIB_CATEGORY",
                    "Client library category '" + category + "' is never referenced by a template"
                            + " or another client library.",
                    root.relativize(entry.getValue()).toString().replace('\\', '/'),
                    TextRegion.forWholeFile(),
                    category,
                    "Reference the category from an HTL/JSP template (clientlib call)"
                            + " or delete the client library.",
                    List.of()));
        }
        return violations;
    }

    private static boolean isClientlibDefinition(Path path) {
        String normalized = path.toString().replace('\\', '/');
        return path.getFileName().toString().equals(".content.xml")
                && (normalized.contains("/clientlib") || normalized.contains("/clientLib"))
                && !isIgnored(normalized);
    }

    /** Build output, frontend dependencies and VCS metadata are never AEM content. */
    private static boolean isIgnored(String normalizedPath) {
        return normalizedPath.contains("/target/") || normalizedPath.contains("/node_modules/")
                || normalizedPath.contains("/.git/") || normalizedPath.contains("/dist/")
                || normalizedPath.contains("/.idea/") || normalizedPath.contains("/.vscode/");
    }

    /**
     * Files that can issue a clientlib call. A {@code .js} file or a plain {@code .content.xml} cannot
     * load a client library, so treating them as a haystack only invented references.
     */
    private static boolean isTemplate(Path path) {
        if (isClientlibDefinition(path)) {
            return false;
        }
        String name = path.getFileName().toString();
        String normalized = path.toString().replace('\\', '/');
        if (isIgnored(normalized)) {
            return false;
        }
        return name.endsWith(".html") || name.endsWith(".jsp");
    }

    /**
     * Content XML that can carry a page-policy {@code clientlibs} list. Client library definitions
     * are excluded: they declare their own categories and the rule already reads their dependencies.
     */
    private static boolean isContentDefinition(Path path) {
        if (isClientlibDefinition(path)) {
            return false;
        }
        String name = path.getFileName().toString();
        return name.endsWith(".content.xml") && !isIgnored(path.toString().replace('\\', '/'));
    }

    /**
     * Marks exactly the categories a file loads.
     *
     * <p>Only the clientlib load argument is read and only whole list entries are compared, so
     * {@code site} stays orphaned when the page loads {@code site-header}.
     */
    private void markReferences(Path file, Pattern loadPattern, Set<String> categories,
                                Set<String> referenced) {
        if (referenced.containsAll(categories)) {
            return;
        }
        try {
            if (Files.size(file) > MAX_SCAN_BYTES) {
                return;
            }
            // Categories are normalised to lower case, so the argument text must be lower-cased too —
            // otherwise any camelCase category could never be matched and was always "orphaned".
            String content = Files.readString(file).toLowerCase(Locale.ROOT);
            Matcher matcher = loadPattern.matcher(content);
            while (matcher.find()) {
                String value = matcher.group(1) != null ? matcher.group(1)
                        : matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
                for (String token : TOKEN_SEPARATOR.split(value)) {
                    String category = token.strip().replaceAll("^['\"\\[]+|['\"\\]]+$", "");
                    if (!category.isEmpty() && categories.contains(category)) {
                        referenced.add(category);
                    }
                }
            }
        } catch (IOException ignored) {
            // unreadable template: skip
        }
    }

    private List<String> categories(Path clientlib, Pattern pattern) {
        try {
            if (Files.size(clientlib) > MAX_SCAN_BYTES) {
                return List.of();
            }
            Matcher matcher = pattern.matcher(Files.readString(clientlib));
            List<String> categories = new ArrayList<>();
            while (matcher.find()) {
                for (String token : matcher.group(1).split(",")) {
                    String category = token.strip().replaceAll("^['\"\\[]+|['\"\\]]+$", "")
                            .toLowerCase(Locale.ROOT);
                    if (!category.isBlank()) {
                        categories.add(category);
                    }
                }
            }
            return categories;
        } catch (IOException e) {
            return List.of();
        }
    }

    private boolean isPlatformCategory(String category) {
        return category.startsWith("cq.") || category.startsWith("granite.")
                || category.startsWith("foundation.") || category.startsWith("core.wcm.components.");
    }
}
