package io.github.rohithv16.aem.analyser.core.rules.impl;

import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.graph.node.OSGiComponentNode;
import io.github.rohithv16.aem.analyser.core.model.report.RelatedLocation;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.RuleContext;
import io.github.rohithv16.aem.analyser.core.rules.RuleEvaluator;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rule AEM-DUP-001 — Duplicate / Conflicting Servlet Endpoints.
 *
 * <p>Detects when two or more OSGi servlets claim the same endpoint with identical service ranking:
 * the same {@code sling.servlet.paths} entry, or a resourceType registration whose
 * resourceType/selector/extension/method tuples overlap. In Apache Sling, either shape creates
 * silent runtime hijacking where only one servlet handles requests depending on bundle startup
 * ordering.
 *
 * <p>Sling treats {@code sling.servlet.selectors}, {@code extensions} and {@code methods} as sets
 * of alternatives: a servlet registered for selectors {@code {a,b}} serves
 * {@code resourceType.b.html} exactly like one registered for {@code {b}}, so the collision test is
 * set intersection per dimension, never equality of the joined lists.
 *
 * <p>Each dimension has its own Sling default, and they are not interchangeable:
 * <ul>
 *   <li>{@code sling.servlet.methods} — an absent value is <em>not</em> "no method": Sling binds
 *       the servlet to {@code GET} and {@code HEAD}
 *       ({@code ServletResourceProviderFactory.DEFAULT_SERVLET_METHODS}; the reference
 *       documentation: "If this property is missing, the value defaults to GET and HEAD,
 *       regardless of which methods are actually implemented/handled by the servlet"). A declared
 *       {@code *} is the only value meaning every method. Hence {@code methods=GET} and an omitted
 *       {@code methods} are the same registration. The analyser follows the documented contract
 *       unconditionally: {@code ServletResourceProviderFactory} only substitutes the GET/HEAD set
 *       when the servlet declares no extensions and no paths, and otherwise leaves the registration
 *       method-less (wider than the documentation promises), so the narrower documented default is
 *       the safe reading.</li>
 *   <li>{@code sling.servlet.selectors} / {@code sling.servlet.extensions} — an absent value is the
 *       registration with no selector resp. no extension segment, which Sling resolves only for a
 *       request without one ({@code ServletResourceProviderFactory.addByType} maps an empty
 *       selector list to a single {@code null} entry that adds no segment). Those are not
 *       wildcards: they collide with the same omission, not with a named selector or extension.</li>
 * </ul>
 * The defaults are only applied to resourceType registrations; a path registration ignores
 * selectors/extensions/methods entirely unless {@code sling.servlet.paths.strict} is set, so path
 * conflicts are compared on the path alone.
 */
public final class AemDup001Rule implements RuleEvaluator {

    /** Sling's default for an absent {@code sling.servlet.methods}. */
    private static final Set<String> DEFAULT_METHODS = Set.of("GET", "HEAD");

    /** The one {@code sling.servlet.methods} value that binds a servlet to every method. */
    private static final String ALL_METHODS = "*";

    @Override
    public String getRuleId() {
        return RuleId.AEM_DUP_001.id();
    }

    @Override
    public List<Violation> evaluate(RuleContext context) {
        List<Violation> violations = new ArrayList<>();
        Map<String, List<ServletRegistration>> pathMap = new HashMap<>();
        List<ServletRegistration> resourceTypeServlets = new ArrayList<>();

        for (OSGiComponentNode component : context.components()) {
            if (!isServlet(component)) {
                continue;
            }
            ServletRegistration registration = parseServletRegistration(component);
            for (String path : registration.paths) {
                pathMap.computeIfAbsent(path, key -> new ArrayList<>()).add(registration);
            }
            if (!registration.resourceTypes.isEmpty()) {
                resourceTypeServlets.add(registration);
            }
        }

        collectPathConflicts(context, pathMap, violations);
        collectResourceTypeConflicts(context, resourceTypeServlets, violations);
        return violations;
    }

    /**
     * Reports every servlet that contends for the same registered path at an identical ranking.
     *
     * <p>A ranking difference is not a conflict: the higher ranking wins the path outright, so a
     * ranked override next to a servlet at the default {@code 0} is a legitimate registration. The
     * peer must therefore come from the same ranking group as the reported servlet — pairing a
     * ranking-0 servlet with the bucket's first servlet at rank 10 claimed a ranking equality that
     * does not exist and failed the gate on a servlet nothing shadows.
     */
    private void collectPathConflicts(RuleContext context,
                                      Map<String, List<ServletRegistration>> registrations,
                                      List<Violation> violations) {
        for (Map.Entry<String, List<ServletRegistration>> entry : registrations.entrySet()) {
            Map<Integer, List<ServletRegistration>> byRanking = new LinkedHashMap<>();
            for (ServletRegistration registration : entry.getValue()) {
                byRanking.computeIfAbsent(registration.ranking, key -> new ArrayList<>()).add(registration);
            }
            for (List<ServletRegistration> group : byRanking.values()) {
                if (group.size() <= 1) {
                    continue;
                }
                ServletRegistration first = group.get(0);
                for (int i = 1; i < group.size(); i++) {
                    ServletRegistration other = group.get(i);
                    violations.add(new Violation(
                            RuleId.AEM_DUP_001.id(),
                            RuleId.AEM_DUP_001.defaultLevel(),
                            "DUPLICATE_SERVLET_PATH",
                            String.format(
                                    "Servlet '%s' conflicts with '%s': both claim sling.servlet.paths = '%s'"
                                            + " with identical service.ranking (%d).",
                                    other.component.getComponentClassFqn(),
                                    first.component.getComponentClassFqn(), entry.getKey(), other.ranking),
                            relativePath(context, other.component.getFilePath()),
                            new TextRegion(other.component.getSourceLocation().line(), 1,
                                    other.component.getSourceLocation().line(), 1),
                            entry.getKey(),
                            "Differentiate servlet paths or assign explicit service.ranking to define precedence.",
                            List.of(relatedLocation(context, first))));
                }
            }
        }
    }

    /**
     * Reports each servlet whose resourceType registration tuple overlaps an earlier servlet's at the
     * same {@code service.ranking}, naming the closest conflicting peer.
     *
     * <p>Intersection, not equality: two servlets can share several resourceTypes and {@code {a,b}}
     * vs {@code {b}} share only one selector, so no single joined key can carry the answer. A ranking
     * difference is skipped because the higher ranking resolves the shadowing and Sling then has no
     * ambiguity to report.
     *
     * <p>One finding per servlet, not per pair: the report deduplicates on (rule, file, line), so a
     * servlet that collides with three peers cannot produce three rows anchored on itself anyway.
     * Picking its closest peer (an identical tuple first, then the widest overlap) keeps the useful
     * pair visible instead of letting the earliest peer win by discovery order.
     */
    private void collectResourceTypeConflicts(RuleContext context,
                                              List<ServletRegistration> servlets,
                                              List<Violation> violations) {
        for (int j = 1; j < servlets.size(); j++) {
            ServletRegistration other = servlets.get(j);
            ServletRegistration first = null;
            SharedEndpoint best = null;
            for (int i = 0; i < j; i++) {
                ServletRegistration candidate = servlets.get(i);
                if (candidate.component == other.component || candidate.ranking != other.ranking) {
                    continue;
                }
                SharedEndpoint shared = SharedEndpoint.of(candidate, other);
                if (shared != null && (best == null || shared.overlapScore() > best.overlapScore())) {
                    first = candidate;
                    best = shared;
                }
            }
            if (first == null) {
                continue;
            }
            violations.add(new Violation(
                    RuleId.AEM_DUP_001.id(),
                    RuleId.AEM_DUP_001.defaultLevel(),
                    "DUPLICATE_RESOURCE_TYPE_SERVLET",
                    String.format(
                            "Servlet '%s' conflicts with '%s': both claim %s with %s"
                                    + " at identical service.ranking (%d).",
                            other.component.getComponentClassFqn(),
                            first.component.getComponentClassFqn(),
                            best.describeResourceTypes(), best.describeDimensions(),
                            other.ranking),
                    relativePath(context, other.component.getFilePath()),
                    new TextRegion(other.component.getSourceLocation().line(), 1,
                            other.component.getSourceLocation().line(), 1),
                    best.key(),
                    "Differentiate selectors/extensions/methods or define explicit service.ranking.",
                    List.of(relatedLocation(context, first))));
        }
    }

    private RelatedLocation relatedLocation(RuleContext context, ServletRegistration registration) {
        return new RelatedLocation(
                "Conflicting servlet: " + registration.component.getComponentClassFqn(),
                relativePath(context, registration.component.getFilePath()),
                new TextRegion(registration.component.getSourceLocation().line(), 1,
                        registration.component.getSourceLocation().line(), 1));
    }

    private boolean isServlet(OSGiComponentNode component) {
        if (component.getServiceInterfaces().stream().anyMatch(i -> i.endsWith("Servlet"))) {
            return true;
        }
        return component.getSuperClass()
                .map(sc -> sc.contains("SlingSafeMethodsServlet") || sc.contains("SlingAllMethodsServlet") || sc.contains("HttpServlet"))
                .orElse(false);
    }

    private ServletRegistration parseServletRegistration(OSGiComponentNode component) {
        List<String> paths = new ArrayList<>();
        List<String> resourceTypes = new ArrayList<>();
        List<String> selectors = new ArrayList<>();
        List<String> extensions = new ArrayList<>();
        List<String> methods = new ArrayList<>();
        int ranking = 0;

        for (String prop : component.getComponentProperties()) {
            String lower = prop.toLowerCase();
            if (lower.startsWith("sling.servlet.paths=")) {
                paths.addAll(extractValues(prop.substring("sling.servlet.paths=".length())));
            } else if (lower.startsWith("sling.servlet.resourcetypes=")) {
                resourceTypes.addAll(extractValues(prop.substring("sling.servlet.resourcetypes=".length())));
            } else if (lower.startsWith("sling.servlet.selectors=")) {
                selectors.addAll(extractValues(prop.substring("sling.servlet.selectors=".length())));
            } else if (lower.startsWith("sling.servlet.extensions=")) {
                extensions.addAll(extractValues(prop.substring("sling.servlet.extensions=".length())));
            } else if (lower.startsWith("sling.servlet.methods=")) {
                methods.addAll(extractValues(prop.substring("sling.servlet.methods=".length())));
            } else if (lower.startsWith("service.ranking=")) {
                try {
                    ranking = Integer.parseInt(prop.substring("service.ranking=".length()).trim());
                } catch (NumberFormatException malformedRanking) {
                    // A non-numeric ranking keeps the default (0): the endpoint is still compared,
                    // only the ranking dimension is left at its Sling default.
                }
            }
        }

        // Only an explicit list entry is an alternative; a path-only servlet declares no resourceType.
        return new ServletRegistration(component, paths, new LinkedHashSet<>(resourceTypes),
                alternatives(selectors), alternatives(extensions), methodAlternatives(methods), ranking);
    }

    /**
     * An absent selector/extension list is the registration without that URL segment, represented by
     * the empty string: Sling resolves it for requests that carry no selector/extension and not for
     * requests that do, so it must not be widened into a wildcard.
     */
    private Set<String> alternatives(List<String> values) {
        LinkedHashSet<String> set = new LinkedHashSet<>(values);
        if (set.isEmpty()) {
            set.add("");
        }
        return set;
    }

    /**
     * The request methods Sling binds this registration to.
     *
     * <p>An absent {@code sling.servlet.methods} is not "no method": Sling defaults it to GET and
     * HEAD, so it overlaps a declaration of GET. {@code *} is the only all-methods value and is kept
     * as a wildcard for the intersection.
     */
    private Set<String> methodAlternatives(List<String> declared) {
        if (declared.isEmpty()) {
            return new LinkedHashSet<>(DEFAULT_METHODS);
        }
        LinkedHashSet<String> set = new LinkedHashSet<>(declared);
        if (set.contains(ALL_METHODS)) {
            return new LinkedHashSet<>(List.of(ALL_METHODS));
        }
        return set;
    }

    /**
     * Splits one property value into its alternatives.
     *
     * <p>{@code @Component(property = "sling.servlet.selectors={a,b}")} and the SCR descriptor form
     * {@code selectors=[a,b]} both carry a bracketed list, so the delimiters belong to the value
     * syntax and not to the entry: leaving {@code {} a} in the set would hide the very overlap this
     * rule looks for.
     */
    private List<String> extractValues(String raw) {
        return Arrays.stream(raw.split("[,;]"))
                .map(String::strip)
                .map(s -> s.replaceAll("^[\"'\\[{(]+", "").replaceAll("[\"'\\])}]+$", ""))
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private String relativePath(RuleContext context, Path path) {
        return context.relativePath(path);
    }

    private record ServletRegistration(
            OSGiComponentNode component,
            List<String> paths,
            Set<String> resourceTypes,
            Set<String> selectors,
            Set<String> extensions,
            Set<String> methods,
            int ranking
    ) {}

    /**
     * The part of one servlet pair's registration tuples that overlaps on every dimension.
     *
     * <p>{@code null} from {@link #of} means the two servlets cannot serve the same request: at least
     * one dimension (resourceType, selector, extension, method) has an empty intersection.
     */
    private record SharedEndpoint(Set<String> resourceTypes,
                                  Set<String> selectors,
                                  Set<String> extensions,
                                  Set<String> methods,
                                  boolean identicalTuples) {

        static SharedEndpoint of(ServletRegistration first, ServletRegistration other) {
            Set<String> resourceTypes = intersect(first.resourceTypes, other.resourceTypes);
            Set<String> selectors = intersect(first.selectors, other.selectors);
            Set<String> extensions = intersect(first.extensions, other.extensions);
            Set<String> methods = intersectMethods(first.methods, other.methods);
            if (resourceTypes.isEmpty() || selectors.isEmpty() || extensions.isEmpty() || methods.isEmpty()) {
                return null;
            }
            boolean identical = first.resourceTypes.equals(other.resourceTypes)
                    && first.selectors.equals(other.selectors)
                    && first.extensions.equals(other.extensions)
                    && first.methods.equals(other.methods);
            return new SharedEndpoint(resourceTypes, selectors, extensions, methods, identical);
        }

        /** Ranks conflicting peers: full set overlap first so the exact duplicate is named. */
        int overlapScore() {
            int shared = resourceTypes.size() + selectors.size() + extensions.size() + methods.size();
            return identicalTuples ? shared + 100 : shared;
        }

        private static Set<String> intersect(Set<String> first, Set<String> other) {
            Set<String> shared = new LinkedHashSet<>(first);
            shared.retainAll(other);
            return shared;
        }

        /** Intersects the method sets, where {@code *} overlaps every declared method. */
        private static Set<String> intersectMethods(Set<String> first, Set<String> other) {
            if (first.contains(ALL_METHODS)) {
                return new LinkedHashSet<>(other);
            }
            if (other.contains(ALL_METHODS)) {
                return new LinkedHashSet<>(first);
            }
            return intersect(first, other);
        }

        String describeResourceTypes() {
            List<String> sorted = sorted(resourceTypes);
            return sorted.size() == 1
                    ? "resourceType '" + sorted.get(0) + "'"
                    : "resourceTypes '" + String.join("', '", sorted) + "'";
        }

        String describeDimensions() {
            return "shared " + describe("selector", selectors) + ", "
                    + describe("extension", extensions) + ", " + describe("method", methods);
        }

        private static String describe(String dimension, Set<String> values) {
            List<String> sorted = sorted(values);
            if (sorted.size() == 1 && sorted.get(0).isEmpty()) {
                return "the default " + dimension;
            }
            if (sorted.size() == 1 && ALL_METHODS.equals(sorted.get(0))) {
                return "any " + dimension;
            }
            return dimension + "(s) '" + String.join("', '", sorted) + "'";
        }

        /** Stable key for the report: the overlapping tuples, not the whole registration. */
        String key() {
            return String.join(",", sorted(resourceTypes)) + "|" + String.join(",", sorted(selectors))
                    + "|" + String.join(",", sorted(extensions)) + "|" + String.join(",", sorted(methods));
        }

        private static List<String> sorted(Set<String> values) {
            return values.stream().sorted(Comparator.naturalOrder()).toList();
        }
    }
}
