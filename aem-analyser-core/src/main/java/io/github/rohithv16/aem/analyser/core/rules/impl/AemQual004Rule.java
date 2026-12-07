package io.github.rohithv16.aem.analyser.core.rules.impl;

import io.github.rohithv16.aem.analyser.core.model.graph.TextRegion;
import io.github.rohithv16.aem.analyser.core.model.graph.node.JavaClassNode;
import io.github.rohithv16.aem.analyser.core.model.graph.node.OSGiComponentNode;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import io.github.rohithv16.aem.analyser.core.rules.RuleContext;
import io.github.rohithv16.aem.analyser.core.rules.RuleEvaluator;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rule AEM-QUAL-004 — Unsafe Mutable State in OSGi Component (Cloud Manager CQBP-ThreadSafety / WTTech AEM-3).
 *
 * <p>Flags OSGi {@code @Component} or servlet classes that own per-request or per-session state in class
 * fields (such as {@code ResourceResolver}, {@code Session}, {@code PageManager}, {@code AssetManager},
 * {@code Node}). OSGi components are singletons by default; storing request or session context in fields
 * causes race conditions, data leaks, and memory exhaustion.
 *
 * <p>A field that is a Declarative Services reference ({@code @Reference}) is <em>not</em> such state:
 * DS hands the component a shared service instance whose lifecycle the container owns, and the component
 * never closes or mutates it. Adobe documents exactly that for {@code QueryBuilder}
 * ({@code @Reference private QueryBuilder builder;}). The exemption is therefore decided from the field's
 * injection and from whether the platform ever registers its type as a service — not from a type name:
 * see {@link #SESSION_DERIVED_FQNS}.
 *
 * <p>Field types reach this rule already resolved to fully-qualified names ({@code OsgiComponentVisitor} →
 * {@code AnnotationUtils.resolveTypeName}). Matching therefore uses exact FQNs plus a product-package
 * prefix test, so a project type that merely shares a simple name ({@code com.acme.core.models.Node})
 * is not reported. Bare simple names only apply to genuinely unresolved types (default-package sources).
 */
public final class AemQual004Rule implements RuleEvaluator {

    /** Thread-unsafe product types, matched exactly. */
    private static final Set<String> UNSAFE_FIELD_TYPE_FQNS = Set.of(
            "org.apache.sling.api.resource.ResourceResolver",
            "javax.jcr.Session",
            "com.day.cq.wcm.api.PageManager",
            "com.day.cq.dam.api.AssetManager",
            "javax.jcr.Node",
            "com.day.cq.search.QueryBuilder",
            "com.day.cq.tagging.TagManager",
            "org.apache.sling.api.SlingHttpServletRequest",
            "org.apache.sling.api.SlingHttpServletResponse"
    );

    /**
     * Simple names of the same types. Applied only when the field type could not be qualified, or when a
     * type in a product package carries the name (product implementations such as {@code ...PageManagerImpl}).
     */
    private static final Set<String> UNSAFE_FIELD_TYPE_NAMES = Set.of(
            "ResourceResolver",
            "Session",
            "PageManager",
            "AssetManager",
            "Node",
            "QueryBuilder",
            "TagManager",
            "SlingHttpServletRequest",
            "SlingHttpServletResponse"
    );

    /**
     * The subset of the unsafe types that AEM hands out from a {@code ResourceResolver} or
     * {@code Session} — {@code adaptTo(...)}, {@code resolver.getResource(...).adaptTo(PageManager.class)},
     * {@code getTagManager()}, {@code login(...)} — instead of registering them as OSGi services. DS can
     * never supply one of these, so {@code @Reference} on such a field is not evidence of a
     * container-managed instance: the component still ends up owning per-request or per-session state.
     * Only the remaining unsafe type ({@code com.day.cq.search.QueryBuilder}) is a genuine service
     * interface, which is why an injected reference to it is safe and an injected reference to these is
     * not.
     */
    private static final Set<String> SESSION_DERIVED_FQNS = Set.of(
            "org.apache.sling.api.resource.ResourceResolver",
            "javax.jcr.Session",
            "com.day.cq.wcm.api.PageManager",
            "com.day.cq.dam.api.AssetManager",
            "javax.jcr.Node",
            "com.day.cq.tagging.TagManager",
            "org.apache.sling.api.SlingHttpServletRequest",
            "org.apache.sling.api.SlingHttpServletResponse"
    );

    /** Simple names of {@link #SESSION_DERIVED_FQNS}, for unresolved types. */
    private static final Set<String> SESSION_DERIVED_NAMES = Set.of(
            "ResourceResolver",
            "Session",
            "PageManager",
            "AssetManager",
            "Node",
            "TagManager",
            "SlingHttpServletRequest",
            "SlingHttpServletResponse"
    );

    /** Packages owned by Adobe/the platform; a type here is a product type rather than project code. */
    private static final List<String> PRODUCT_PACKAGE_PREFIXES = List.of(
            "com.adobe.cq.",
            "com.day.cq.",
            "org.apache.sling.",
            "javax.jcr.",
            "javax.servlet."
    );

    @Override
    public String getRuleId() {
        return RuleId.AEM_QUAL_004.id();
    }

    @Override
    public List<Violation> evaluate(RuleContext context) {
        List<Violation> violations = new ArrayList<>();
        Set<String> projectTypes = projectTypes(context);
        for (OSGiComponentNode component : context.components()) {
            Map<String, String> references = component.getReferences();
            for (OSGiComponentNode.DeclaredField field : component.getDeclaredFields()) {
                if (!isUnsafeType(field.typeName(), projectTypes)
                        || isInjectedService(field, references)) {
                    continue;
                }
                String relPath = relativePath(context, component.getFilePath());
                int line = field.location() != null ? field.location().line() :
                        (component.getSourceLocation() != null ? component.getSourceLocation().line() : 1);

                violations.add(new Violation(
                        RuleId.AEM_QUAL_004.id(),
                        RuleId.AEM_QUAL_004.defaultLevel(),
                        "UNSAFE_COMPONENT_STATE",
                        String.format("OSGi component '%s' declares non-thread-safe field '%s' of type '%s'. OSGi components are singletons; storing session or request objects as fields causes race conditions and memory leaks.",
                                component.getComponentClassFqn(), field.name(), field.typeName()),
                        relPath,
                        new TextRegion(line, 1, line, 1),
                        field.name(),
                        String.format("Obtain '%s' as a local variable within method execution (e.g. via request.getResourceResolver() or try-with-resources) and do not store it as a class field.", field.typeName()),
                        List.of()
                ));
            }
        }
        return violations;
    }

    /**
     * True when the field is a Declarative Services reference to a service the platform actually
     * registers. The container then owns the instance, the component only calls it, and holding the
     * reference is the documented pattern ({@code @Reference private QueryBuilder builder;}). A field
     * that merely carries {@code @Reference} on a session-resolved type is still shared request state —
     * see {@link #SESSION_DERIVED_FQNS} — so the exemption needs both facts, never the type name alone.
     */
    private static boolean isInjectedService(OSGiComponentNode.DeclaredField field,
                                             Map<String, String> references) {
        return references != null
                && references.containsKey(field.name())
                && !isSessionDerived(field.typeName());
    }

    /** Whether the type is one AEM resolves from a session rather than registering as a service. */
    private static boolean isSessionDerived(String typeName) {
        if (typeName == null) {
            return false;
        }
        return SESSION_DERIVED_FQNS.contains(typeName)
                || SESSION_DERIVED_NAMES.contains(simpleName(typeName));
    }

    private boolean isUnsafeType(String typeName, Set<String> projectTypes) {
        if (typeName == null || typeName.isBlank()) {
            return false;
        }
        if (UNSAFE_FIELD_TYPE_FQNS.contains(typeName)) {
            return true;
        }
        if (!UNSAFE_FIELD_TYPE_NAMES.contains(simpleName(typeName))) {
            return false;
        }
        int lastDot = typeName.lastIndexOf('.');
        if (lastDot < 0) {
            // Unresolved simple name: nothing else to go on, so trust the unsafe simple name.
            return true;
        }
        // A type the project declares itself is project code, whatever it is called.
        if (projectTypes.contains(typeName)) {
            return false;
        }
        // Qualified but unknown to the project index: only a product-package type is a product type.
        return isProductPackage(typeName);
    }

    private static String simpleName(String typeName) {
        int lastDot = typeName.lastIndexOf('.');
        return lastDot < 0 ? typeName : typeName.substring(lastDot + 1);
    }

    private static boolean isProductPackage(String typeName) {
        for (String prefix : PRODUCT_PACKAGE_PREFIXES) {
            if (typeName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Every type the analysed project declares, across all its modules, so a project class can never be
     * mistaken for a product type just because it shares a simple name.
     */
    private static Set<String> projectTypes(RuleContext context) {
        Set<String> types = new HashSet<>();
        if (context.buildResult() == null) {
            return types;
        }
        addKeys(types, context.buildResult().componentsByFqn());
        addKeys(types, context.buildResult().classNodes());
        addKeys(types, context.buildResult().modelNodes());
        return types;
    }

    private static void addKeys(Set<String> target, Map<String, ? extends JavaClassNode> nodes) {
        if (nodes != null) {
            target.addAll(nodes.keySet());
        }
    }

    private String relativePath(RuleContext context, Path path) {
        return context.relativePath(path);
    }
}
