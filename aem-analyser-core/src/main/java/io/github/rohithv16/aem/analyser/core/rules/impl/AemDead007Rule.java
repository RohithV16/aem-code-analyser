package io.github.rohithv16.aem.analyser.core.rules.impl;

import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.htl.CqComponentDefinition;
import io.github.rohithv16.aem.analyser.core.model.htl.HtlIncludeRef;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.RuleContext;
import io.github.rohithv16.aem.analyser.core.rules.RuleEvaluator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rule AEM-DEAD-007 — broken HTL template composition.
 *
 * <p>Sightly resolves {@code data-sly-include} at request time, so a renamed, moved or mis-pathed
 * include costs nothing at build time and only shows up as an empty region on one page. This rule
 * resolves every literal include the way Sling does and reports</p>
 *
 * <ul>
 *   <li>an include whose target file does not exist, and</li>
 *   <li>an include cycle ({@code a.html → b.html → a.html}), reported once at the edge that closes
 *       the cycle.</li>
 * </ul>
 *
 * <p>Dynamic targets ({@code ${model.tpl}}) and absolute repository paths ({@code /libs/...},
 * {@code /apps/...}) cannot be resolved against the analysed tree and are never reported.</p>
 *
 * <p>Sling resolves a relative include on the search path of the current resource, which walks the
 * {@code sling:resourceSuperType} chain ({@code ResourceResolution.getResourceFromSearchPath}). A
 * page component that extends {@code core/wcm/components/page/v3/page} and includes a fragment the
 * core page ships therefore renders correctly, and must not be reported. On a miss this rule walks
 * the supertype chain over the project's own {@code cq:Component} index: a fragment found in an
 * ancestor component is silent, and a chain that leaves the project (a core/foundation supertype
 * the tree does not ship) is unresolvable — the same {@code cannot tell} policy applied to absolute
 * paths, so it stays silent rather than inventing a finding.</p>
 */
public final class AemDead007Rule implements RuleEvaluator {

    @Override
    public String getRuleId() {
        return RuleId.AEM_DEAD_007.id();
    }

    @Override
    public List<Violation> evaluate(RuleContext context) {
        List<Violation> violations = new ArrayList<>();
        List<HtlIncludeRef> includes = context.htlIncludes();
        if (includes.isEmpty()) {
            return violations;
        }

        Map<Path, List<Edge>> edgesByFile = new LinkedHashMap<>();
        Set<Path> knownFiles = new LinkedHashSet<>();
        List<CqComponentDefinition> components = context.cqComponents() == null
                ? List.of() : context.cqComponents();
        Map<String, CqComponentDefinition> componentsByType = indexByResourceType(components);
        for (HtlIncludeRef include : includes) {
            if (include.filePath() == null || include.target() == null) {
                continue;
            }
            String target = include.target().strip();
            if (!isResolvable(target)) {
                continue;
            }
            Path source = include.filePath().toAbsolutePath().normalize();
            knownFiles.add(source);
            Path resolved = source.getParent().resolve(target).normalize();
            if (!Files.isRegularFile(resolved)) {
                Resolution inherited = resolveThroughSuperType(source, target, components, componentsByType);
                if (inherited.undetermined()) {
                    // The target may live in a supertype this tree does not ship (core/foundation):
                    // Sling would find it, so a miss here is not evidence that the block is broken.
                    continue;
                }
                if (inherited.path() != null) {
                    resolved = inherited.path();
                }
            }
            Edge edge = new Edge(include, source, resolved);
            edgesByFile.computeIfAbsent(source, key -> new ArrayList<>()).add(edge);
            if (Files.isRegularFile(resolved)) {
                knownFiles.add(resolved);
            } else {
                violations.add(missingInclude(context, edge));
            }
        }

        violations.addAll(cycles(context, edgesByFile, knownFiles));
        return violations;
    }

    private Violation missingInclude(RuleContext context, Edge edge) {
        return new Violation(
                RuleId.AEM_DEAD_007.id(),
                RuleId.AEM_DEAD_007.defaultLevel(),
                "BROKEN_HTL_INCLUDE",
                "data-sly-include target '" + edge.reference().target() + "' does not exist relative to"
                        + " the including template; the block renders empty at request time.",
                context.relativePath(edge.source()),
                region(edge.reference()),
                null,
                "Correct the include path, or restore the template that was renamed or moved.",
                List.of());
    }

    private static Violation includeCycle(RuleContext context, Edge closingEdge, List<String> cycle) {
        return new Violation(
                RuleId.AEM_DEAD_007.id(),
                RuleId.AEM_DEAD_007.defaultLevel(),
                "HTL_INCLUDE_CYCLE",
                "data-sly-include cycle: " + String.join(" -> ", cycle)
                        + ". Sightly cannot resolve a recursive include; rendering fails or recurses"
                        + " until the request is aborted.",
                context.relativePath(closingEdge.source()),
                region(closingEdge.reference()),
                null,
                "Break the cycle by including a leaf template or guarding the recursive include.",
                List.of());
    }

    private static TextRegion region(HtlIncludeRef reference) {
        int column = Math.max(1, reference.column());
        return new TextRegion(reference.line(), column, reference.line(), column + 15);
    }

    /**
     * A literal, relative template path. Anything absolute belongs to a repository path outside the
     * analysed tree (typically {@code /libs}); anything else non-literal was already dropped by the
     * scanner.
     */
    private static boolean isResolvable(String target) {
        if (target.isEmpty() || target.startsWith("/") || target.startsWith("\\")) {
            return false;
        }
        if (target.contains("${") || target.contains("://")) {
            return false;
        }
        return true;
    }

    /** Sling's search path walks at most a handful of levels; a longer chain is a content bug. */
    private static final int MAX_SUPERTYPE_DEPTH = 10;

    /**
     * Resolves {@code target} the way Sling's search path does: walk {@code sling:resourceSuperType}
     * from the component that owns the including template.
     *
     * <p>Three outcomes, because "not found here" is not the same as "broken":</p>
     *
     * <ul>
     *   <li>{@link Resolution#found(Path)} — the fragment exists in an ancestor component;</li>
     *   <li>{@link Resolution#notFound()} — the chain ends at a component the project ships, so the
     *       fragment genuinely does not exist;</li>
     *   <li>{@link Resolution#unknown()} — the chain leaves the analysed tree (a
     *       {@code core/wcm} or {@code foundation} supertype, or a cycle longer than the bound), so
     *       the analyser cannot tell and must stay silent.</li>
     * </ul>
     */
    private static Resolution resolveThroughSuperType(Path source, String target,
                                                      List<CqComponentDefinition> components,
                                                      Map<String, CqComponentDefinition> componentsByType) {
        CqComponentDefinition current = owningComponent(source, components);
        Set<String> seen = new LinkedHashSet<>();
        for (int depth = 0; current != null && depth < MAX_SUPERTYPE_DEPTH; depth++) {
            String superType = current.resourceSuperType();
            if (superType == null || superType.isBlank()) {
                return Resolution.notFound();
            }
            String key = normalizeResourceType(superType);
            if (!seen.add(key)) {
                return Resolution.unknown();
            }
            CqComponentDefinition parent = componentsByType.get(key);
            if (parent == null) {
                // Not shipped by this project: Sling may still resolve it from /libs.
                return Resolution.unknown();
            }
            Path candidate = parent.componentDirectory().toAbsolutePath().normalize()
                    .resolve(target).normalize();
            if (Files.isRegularFile(candidate)) {
                return Resolution.found(candidate);
            }
            current = parent;
        }
        return current == null ? Resolution.notFound() : Resolution.unknown();
    }

    /** The nearest {@code cq:Component} whose directory contains the template, if any. */
    private static CqComponentDefinition owningComponent(Path source, List<CqComponentDefinition> components) {
        CqComponentDefinition owner = null;
        int ownerDepth = -1;
        for (CqComponentDefinition component : components) {
            if (component.componentDirectory() == null) {
                continue;
            }
            Path directory = component.componentDirectory().toAbsolutePath().normalize();
            if (source.startsWith(directory) && directory.getNameCount() > ownerDepth) {
                owner = component;
                ownerDepth = directory.getNameCount();
            }
        }
        return owner;
    }

    private static Map<String, CqComponentDefinition> indexByResourceType(List<CqComponentDefinition> components) {
        Map<String, CqComponentDefinition> byType = new LinkedHashMap<>();
        for (CqComponentDefinition component : components) {
            String type = component.resourceType();
            if (type != null && !type.isBlank()) {
                byType.putIfAbsent(normalizeResourceType(type), component);
            }
        }
        return byType;
    }

    /**
     * Resource types are indexed without a leading slash and without the {@code apps/} or
     * {@code libs/} mount, so {@code /apps/acme/components/base-card}, {@code apps/acme/components/
     * base-card} and {@code acme/components/base-card} are one key.
     */
    private static String normalizeResourceType(String resourceType) {
        String type = resourceType.strip();
        while (type.startsWith("/")) {
            type = type.substring(1);
        }
        if (type.startsWith("apps/")) {
            type = type.substring("apps/".length());
        } else if (type.startsWith("libs/")) {
            type = type.substring("libs/".length());
        }
        while (type.endsWith("/")) {
            type = type.substring(0, type.length() - 1);
        }
        return type;
    }

    /**
     * Depth-first search over existing include edges. A back edge to a file already on the current
     * stack is one cycle; only the edge that closes it is reported, so a two-node cycle yields one
     * finding rather than one per participant.
     */
    private static List<Violation> cycles(RuleContext context, Map<Path, List<Edge>> edgesByFile,
                                          Set<Path> knownFiles) {
        List<Violation> violations = new ArrayList<>();
        Map<Path, Integer> state = new HashMap<>();
        List<Path> stack = new ArrayList<>();
        for (Path file : knownFiles) {
            if (state.getOrDefault(file, 0) == 0) {
                visit(context, file, edgesByFile, state, stack, violations);
            }
        }
        return violations;
    }

    private static void visit(RuleContext context, Path file, Map<Path, List<Edge>> edgesByFile,
                              Map<Path, Integer> state, List<Path> stack, List<Violation> violations) {
        state.put(file, 1);
        stack.add(file);
        for (Edge edge : edgesByFile.getOrDefault(file, List.of())) {
            Path target = edge.target();
            if (!Files.isRegularFile(target)) {
                continue;
            }
            int targetState = state.getOrDefault(target, 0);
            if (targetState == 1) {
                int start = stack.indexOf(target);
                List<String> cycle = new ArrayList<>();
                for (int i = start; i < stack.size(); i++) {
                    cycle.add(name(context, stack.get(i)));
                }
                cycle.add(name(context, target));
                violations.add(includeCycle(context, edge, cycle));
            } else if (targetState == 0) {
                visit(context, target, edgesByFile, state, stack, violations);
            }
        }
        stack.remove(stack.size() - 1);
        state.put(file, 2);
    }

    private static String name(RuleContext context, Path file) {
        return context.relativePath(file).substring(context.relativePath(file).lastIndexOf('/') + 1);
    }

    private record Edge(HtlIncludeRef reference, Path source, Path target) {
    }

    /**
     * Outcome of a supertype search-path lookup. {@code path != null} means found; otherwise
     * {@code undetermined} distinguishes "cannot tell from this tree" from "genuinely missing".
     */
    private record Resolution(Path path, boolean undetermined) {

        static Resolution found(Path path) {
            return new Resolution(path, false);
        }

        static Resolution notFound() {
            return new Resolution(null, false);
        }

        static Resolution unknown() {
            return new Resolution(null, true);
        }
    }
}
