package io.github.rohithv16.aem.analyser.core.model.report;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Catalogue of rule identifiers with their canonical definitions.
 *
 * <p>The severity of a rule is declared here once. A rule that deliberately reports one subtype at a
 * different level (an inert replication agent is a WARNING while a transport handler that can never
 * run is an ERROR) declares that narrowing in {@link #subtypeSeverities()} instead of writing the
 * literal into its evaluator: {@code --list-rules}, {@code --explain}, the SARIF rule catalogue, the
 * Sonar type and the generated reference page all read the same declaration.
 */
public enum RuleId {
    AEM_DEAD_001("AEM-DEAD-001", "OrphanedOsgiConfiguration",
            "Orphaned OSGi Configuration without matching component or platform PID.",
            Severity.ERROR),
    AEM_DEAD_002A("AEM-DEAD-002A", "GhostConfigurationProperty",
            "Configuration property does not exist in target @ObjectClassDefinition.",
            Severity.WARNING),
    AEM_DEAD_002B("AEM-DEAD-002B", "UnconsumedOcdProperty",
            "OCD Attribute method is never consumed by designating Java component.",
            Severity.WARNING),
    AEM_DEAD_003A("AEM-DEAD-003A", "UnusedOsgiService",
            "OSGi Service has zero injections across bundles and is not a system entry point.",
            Severity.WARNING),
    AEM_DEAD_003B("AEM-DEAD-003B", "UnusedSlingModel",
            "Sling Model has zero Java adaptations and no resourceType binding.",
            Severity.INFO),
    AEM_DEAD_003C("AEM-DEAD-003C", "InactiveDelayedComponent",
            "Component provides no service interfaces and immediate = false.",
            Severity.WARNING),
    AEM_DUP_001("AEM-DUP-001", "DuplicateServletEndpoint",
            "Multiple OSGi servlets claim identical paths or resourceTypes/selectors/methods without ranking distinction.",
            Severity.ERROR),
    AEM_DUP_002("AEM-DUP-002", "DuplicateOsgiConfiguration",
            "Conflicting or duplicate OSGi configuration targeting the same PID in the same runmode context.",
            Severity.WARNING),
    AEM_DUP_003("AEM-DUP-003", "DuplicateSlingModel",
            "Multiple Sling Models bind to the exact same resourceType and adapter interface without condition.",
            Severity.WARNING),
    AEM_DUP_010("AEM-DUP-010", "DuplicateCodeBlock",
            "Duplicate Java code block or method clone detected across repository classes.",
            Severity.WARNING),
    AEM_QUAL_001("AEM-QUAL-001", "PathBoundServletRegistration",
            "Sling servlet registered using paths instead of resource types (CQBP-75).",
            Severity.WARNING),
    AEM_QUAL_002("AEM-QUAL-002", "ProviderTypeImplementation",
            "Custom code implements or extends @ProviderType product interface (CQBP-84).",
            Severity.ERROR),
    AEM_QUAL_003("AEM-QUAL-003", "SlingSchedulerUsage",
            "Sling whiteboard scheduler used instead of Sling Scheduled Jobs (AMSCORE-554).",
            Severity.WARNING),
    AEM_QUAL_004("AEM-QUAL-004", "UnsafeComponentState",
            "Non-thread-safe or session-bound object stored in OSGi component field (AEM-3).",
            Severity.ERROR),
    AEM_QUAL_005("AEM-QUAL-005", "AdministrativeAccessUsage",
            "Deprecated administrative login or resource resolver API used; rejected on AEM as a Cloud Service.",
            Severity.ERROR),
    AEM_DEAD_004("AEM-DEAD-004", "BrokenHtlReference",
            "HTL template references non-existent Java class or Sling Model.",
            Severity.ERROR),
    AEM_COMP_001("AEM-COMP-001", "DeprecatedClassicUiDialog",
            "Component defines deprecated Classic UI dialog.xml instead of Granite UI _cq_dialog.",
            Severity.WARNING),
    AEM_PERF_001("AEM-PERF-001", "UnclosedResourceResolver",
            "ResourceResolver obtained via factory is not closed in try-with-resources or finally.",
            Severity.ERROR),
    AEM_PERF_002("AEM-PERF-002", "UnclosedJcrSession",
            "JCR Session obtained via repository login or adaptation is not logged out or closed.",
            Severity.ERROR),
    AEM_PERF_003("AEM-PERF-003", "OakQueryTraversalRisk",
            "JCR-SQL2 or XPath query lacks path or nodetype restriction, causing Oak traversal errors.",
            Severity.WARNING),
    AEM_CLOUD_001("AEM-CLOUD-001", "HardcodedCloudSecret",
            "Plaintext secret or password found in OSGi configuration file.",
            Severity.ERROR,
            // A config under config.local is a local-SDK-only runmode Cloud Manager never deploys,
            // so the same defect there cannot leak a production secret.
            Map.of("HARDCODED_CLOUD_SECRET_LOCAL_ONLY", Severity.WARNING)),
    AEM_CLOUD_002("AEM-CLOUD-002", "DeprecatedJspUsage",
            "Legacy JSP file found in repository; AEMaaCS requires HTL.",
            Severity.WARNING),
    AEM_WF_001("AEM-WF-001", "UnresolvedWorkflowReference",
            "Workflow launcher points at a model, or a PROCESS step at a class, that the project does not ship.",
            Severity.WARNING),
    AEM_SEC_001("AEM-SEC-001", "UnsafeHtlContextBypass",
            "HTL expression uses @ context='unsafe' bypassing XSS protection.",
            Severity.ERROR),
    AEM_CLOUD_003("AEM-CLOUD-003", "UnmappedSubserviceUser",
            "Java call to getServiceResourceResolver() has no matching ServiceUserMapperImpl.amended mapping or system user definition.",
            Severity.ERROR,
            // A mapping exists but the service user it names is not declared anywhere; the resolver
            // cannot be obtained, but the defect is a missing declaration, not an unmapped call.
            Map.of("UNRESOLVED_SERVICE_USER", Severity.WARNING)),
    AEM_CLOUD_004("AEM-CLOUD-004", "DeprecatedAemApiUsage",
            "Java source imports or uses an API deprecated in AEM as a Cloud Service (AMSCORE-553).",
            Severity.WARNING),
    AEM_CLOUD_005("AEM-CLOUD-005", "InvalidRunmodeFolder",
            "OSGi configuration lives in a runmode folder that is not a recognised AEM runmode.",
            Severity.WARNING),
    AEM_CLOUD_006("AEM-CLOUD-006", "BrokenDispatcherConfig",
            "Dispatcher configuration has an unresolved include, a duplicate ServerName, a vhost without DocumentRoot or a legacy dispatcher.any.",
            Severity.WARNING),
    AEM_CLOUD_007("AEM-CLOUD-007", "OverlappingContentPackageFilter",
            "A content-package filter root is shared across modules, uses replace on a shared root, or points at a platform path.",
            Severity.WARNING),
    AEM_CLOUD_008("AEM-CLOUD-008", "ImmutablePathWrite",
            "Java writes to /apps or /libs at runtime, an area AEM as a Cloud Service keeps immutable.",
            Severity.ERROR),
    AEM_CLOUD_009("AEM-CLOUD-009", "UnreachableDeployableModule",
            "A reactor module ships content or a bundle the all container never installs, or a bundle is embedded outside /install.",
            Severity.ERROR,
            // A container with its own jcr_root or a bundle embedded outside /install is never
            // deployed: the code is dead on arrival. A deployable module that is merely absent from
            // the container is content that does not ship yet, which is a warning.
            Map.of("UNREACHABLE_MODULE", Severity.WARNING)),
    AEM_CLOUD_010("AEM-CLOUD-010", "LegacyReplicationConfiguration",
            "Replication agent content, replication OSGi configuration or a custom transport handler that AEM as a Cloud Service cannot honour.",
            Severity.ERROR,
            // A transport handler is code with nothing to plug into, so it cannot run at all.
            // Replication agent content and OSGi configuration are inert: they configure nothing
            // and are reported so the package can be cleaned up.
            Map.of("LEGACY_REPLICATION_CONTENT", Severity.WARNING,
                    "REPLICATION_OSGI_CONFIG", Severity.WARNING)),
    AEM_QUAL_006("AEM-QUAL-006", "ResolverStoredInComponentField",
            "OSGi component stores a request-scoped ResourceResolver or JCR Session in an instance field.",
            Severity.WARNING, RuleStatus.RETIRED, "1.0.0", "AEM-QUAL-004"),
    AEM_DEAD_005("AEM-DEAD-005", "OrphanedClientlibCategory",
            "A client library category is never referenced by an HTL/JSP template or another client library.",
            Severity.INFO),
    AEM_SEC_002("AEM-SEC-002", "OpenRedirectOrSsrf",
            "User-controlled input flows into a redirect or outbound HTTP request.",
            Severity.WARNING),
    AEM_PERF_004("AEM-PERF-004", "UnboundedQuery",
            "JCR/Oak query has no limit and may scan an unbounded result set.",
            Severity.WARNING),
    AEM_COMP_002("AEM-COMP-002", "MissingResourceTypeComponent",
            "Literal sling:resourceType or data-sly-resource type names no component under the project's /apps prefix.",
            Severity.ERROR),
    AEM_QUAL_008("AEM-QUAL-008", "UnprovidedMandatoryReference",
            "Mandatory @Reference target is declared by project sources but registered by no component.",
            Severity.ERROR),
    AEM_DEAD_007("AEM-DEAD-007", "BrokenHtlInclude",
            "HTL data-sly-include target is missing or forms an include cycle.",
            Severity.WARNING),
    AEM_A11Y_001("AEM-A11Y-001", "ImageWithoutAlt",
            "HTL img element has no alt attribute or data-sly-attribute.alt fallback (WCAG 1.1.1).",
            Severity.WARNING),
    AEM_A11Y_002("AEM-A11Y-002", "LinkWithoutAccessibleName",
            "HTL anchor has no href/data-sly-attribute.href, or no accessible name for icon-only content (WCAG 2.4.4).",
            Severity.WARNING),
    AEM_DEAD_006("AEM-DEAD-006", "MissingTranslationKey",
            "Translation key used by a template or model has no entry in the baseline (en) dictionary.",
            Severity.WARNING,
            // Not a missing key: no baseline dictionary exists at all, so the check could not run.
            Map.of("MISSING_BASELINE_DICTIONARY", Severity.INFO)),
    AEM_QUAL_007("AEM-QUAL-007", "UnregistrableSlingModel",
            "Sling Model injects a request-only type or @RequestAttribute without declaring a request adaptable.",
            Severity.WARNING);

    private final String id;
    private final String name;
    private final String shortDescription;
    private final Severity defaultLevel;
    private final Map<String, Severity> subtypeSeverities;
    private final RuleStatus status;
    private final String since;
    private final String replacedById;

    RuleId(String id, String name, String shortDescription, Severity defaultLevel) {
        this(id, name, shortDescription, defaultLevel, Map.of(), RuleStatus.ACTIVE, introducedIn(id), null);
    }

    /**
     * A rule whose subtypes do not all report at the rule's own level. Every narrowing is a
     * declaration in the catalogue, never a literal in the evaluator, so a published level and an
     * emitted level cannot drift apart.
     *
     * @param subtypeSeverities subtype name to the severity that subtype reports instead of
     *                          {@code defaultLevel}; must differ from the default level
     */
    RuleId(String id, String name, String shortDescription, Severity defaultLevel,
           Map<String, Severity> subtypeSeverities) {
        this(id, name, shortDescription, defaultLevel, subtypeSeverities, RuleStatus.ACTIVE,
                introducedIn(id), null);
    }

    RuleId(String id, String name, String shortDescription, Severity defaultLevel,
           RuleStatus status, String since, String replacedById) {
        this(id, name, shortDescription, defaultLevel, Map.of(), status, since, replacedById);
    }

    RuleId(String id, String name, String shortDescription, Severity defaultLevel,
           Map<String, Severity> subtypeSeverities, RuleStatus status, String since,
           String replacedById) {
        this.id = id;
        this.name = name;
        this.shortDescription = shortDescription;
        this.defaultLevel = defaultLevel;
        this.status = status;
        this.since = since;
        this.replacedById = replacedById;
        Map<String, Severity> declared = new LinkedHashMap<>();
        if (subtypeSeverities != null) {
            for (Map.Entry<String, Severity> entry : subtypeSeverities.entrySet()) {
                String subtype = entry.getKey();
                if (subtype == null || subtype.isBlank() || !subtype.equals(subtype.toUpperCase(java.util.Locale.ROOT))) {
                    throw new IllegalArgumentException(id + ": subtype must be an upper-case name: " + subtype);
                }
                if (entry.getValue() == null || entry.getValue() == defaultLevel) {
                    // A declaration that restates the default is dead weight and hides which
                    // severities are genuinely narrowed.
                    throw new IllegalArgumentException(
                            id + ": subtype " + subtype + " must declare a severity other than " + defaultLevel);
                }
                declared.put(subtype, entry.getValue());
            }
        }
        this.subtypeSeverities = java.util.Collections.unmodifiableMap(declared);
    }

    /**
     * First release a rule shipped in. Rules added after the 1.0 line are stamped 1.1.0; the value is
     * part of {@code rule-ids.lock}, so moving it is a reviewed change, not a comment.
     */
    private static String introducedIn(String id) {
        return switch (id) {
            case "AEM-COMP-002", "AEM-QUAL-008", "AEM-DEAD-007", "AEM-CLOUD-006", "AEM-CLOUD-007" -> "1.1.0";
            default -> "1.0.0";
        };
    }

    public String id() {
        return id;
    }

    public String ruleName() {
        return name;
    }

    public String shortDescription() {
        return shortDescription;
    }

    public Severity defaultLevel() {
        return defaultLevel;
    }

    /**
     * @return the severity {@code subtype} reports: the declared narrowing for that subtype, or the
     *         rule's own level. Evaluators must call this instead of naming a severity literal, and
     *         {@code RuleSeverityConsistencyTest} fails when an emitted severity is not declared.
     */
    public Severity severityFor(String subtype) {
        if (subtype == null) {
            return defaultLevel;
        }
        return subtypeSeverities.getOrDefault(subtype, defaultLevel);
    }

    /**
     * @return the subtypes that report at a level other than {@link #defaultLevel()}, in declaration
     *         order; empty for a rule where every finding uses the rule's own level
     */
    public Map<String, Severity> subtypeSeverities() {
        return subtypeSeverities;
    }

    /**
     * @return every severity this rule can emit, the rule's own level included. The published
     *         severity of the rule is {@link #defaultLevel()}; a finding may only use a level from
     *         this set.
     */
    public Set<Severity> declaredSeverities() {
        Set<Severity> severities = java.util.EnumSet.of(defaultLevel);
        severities.addAll(subtypeSeverities.values());
        return java.util.Collections.unmodifiableSet(severities);
    }

    /** Lifecycle state: active, deprecated or retired. */
    public RuleStatus status() {
        return status;
    }

    /** First analyser release that declared this id. */
    public String since() {
        return since;
    }

    /**
     * @return the id that supersedes this one, empty when there is none. A retired id always names
     *         its replacement so a warning can tell the user what to configure instead.
     */
    public java.util.Optional<String> replacedBy() {
        return java.util.Optional.ofNullable(replacedById);
    }

    /** True when this id no longer has a producer. */
    public boolean isRetired() {
        return status.isRetired();
    }

    public static RuleId fromId(String id) {
        for (RuleId rule : values()) {
            if (rule.id.equals(id)) {
                return rule;
            }
        }
        throw new IllegalArgumentException("Unknown rule id: " + id);
    }
}
