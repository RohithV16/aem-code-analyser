package io.github.rohithv16.aem.analyser.core.discovery;

import io.github.rohithv16.aem.analyser.core.model.discovery.CloudConfigDescriptor;
import io.github.rohithv16.aem.analyser.core.model.discovery.ModuleDescriptor;
import io.github.rohithv16.aem.analyser.core.model.discovery.ModuleClassification;
import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.Profile;
import org.apache.maven.model.io.ModelReader;
import org.codehaus.plexus.util.xml.Xpp3Dom;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generic recursive reactor discovery engine (FEAT-DISC-01/02).
 * Traverses nested POM hierarchies at arbitrary depth without hardcoded module paths,
 * resolving parent-child inheritance and default-active profiles.
 *
 * <p>When the root has no {@code pom.xml} the engine reads the Gradle project graph instead:
 * {@code settings.gradle(.kts)} supplies the root name and the {@code include(...)} list, and each
 * included project's directory supplies the module. The Maven path is unchanged whenever a root
 * POM exists, so a Maven reactor and a Gradle build of the same tree discover the same modules.
 * A Gradle module has no POM, so its packaging is inferred from the tree (a {@code jcr_root}
 * makes it a content package, an aggregator's own {@code include} list makes it {@code pom});
 * anything that is only knowable from build-descriptor metadata (embeds, import ranges) stays
 * unknown rather than being guessed.</p>
 */
public final class ProjectDiscoveryEngine implements AutoCloseable {

    private static final String FILEVAULT_PLUGIN_ARTIFACT = "filevault-package-maven-plugin";
    private static final String BUNDLE_PLUGIN_ARTIFACT = "maven-bundle-plugin";
    private static final String BND_PLUGIN_ARTIFACT = "bnd-maven-plugin";
    private static final String AEM_SDK_API = "aem-sdk-api";
    private static final String UBER_JAR = "uber-jar";
    private static final String POM_FILE = "pom.xml";
    private static final String SETTINGS_GRADLE_KTS = "settings.gradle.kts";
    private static final String SETTINGS_GRADLE = "settings.gradle";
    private static final String BUILD_GRADLE_KTS = "build.gradle.kts";
    private static final String BUILD_GRADLE = "build.gradle";

    private static final Pattern ROOT_PROJECT_NAME =
            Pattern.compile("rootProject\\.name\\s*[=:]\\s*[\"']([^\"']+)[\"']");
    private static final Pattern INCLUDE_CALL =
            Pattern.compile("(?m)^\\s*include\\s*(?:\\(([^)]*)\\)|\\s+([^\\n]+))");
    private static final Pattern PROJECT_DIR_OVERRIDE = Pattern.compile(
            "project\\s*\\(\\s*[\"']:?([^\"']+)[\"']\\s*\\)\\s*\\.projectDir\\s*=\\s*"
                    + "(?:file|new\\s+File)\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*\\)");
    private static final Pattern QUOTED = Pattern.compile("[\"']([^\"']+)[\"']");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");

    private final ModelReader modelReader;
    private final ModuleClassifier classifier = new ModuleClassifier();
    private final OsgiConfigScanner osgiConfigScanner = new OsgiConfigScanner();
    private final CloudConfigDiscoveryEngine cloudConfigEngine = new CloudConfigDiscoveryEngine();
    private final io.github.rohithv16.aem.analyser.core.util.DiagnosticSink diagnostics;
    private final FileInventory inventory;
    private List<String> activeProfiles = List.of();

    public ProjectDiscoveryEngine() {
        this(new io.github.rohithv16.aem.analyser.core.util.DiagnosticSink());
    }

    public ProjectDiscoveryEngine(io.github.rohithv16.aem.analyser.core.util.DiagnosticSink diagnostics) {
        this(null, diagnostics);
    }

    /**
     * @param inventory the run's shared pruned inventory, or {@code null} to let each config scan
     *                  build its own for the subtree it needs
     */
    public ProjectDiscoveryEngine(FileInventory inventory,
                                  io.github.rohithv16.aem.analyser.core.util.DiagnosticSink diagnostics) {
        this.modelReader = new org.apache.maven.model.io.DefaultModelReader();
        this.inventory = inventory;
        this.diagnostics = diagnostics == null
                ? new io.github.rohithv16.aem.analyser.core.util.DiagnosticSink()
                : diagnostics;
    }

    public DiscoveryResult discover(Path projectRoot, List<String> activeProfiles) {
        this.activeProfiles = activeProfiles == null ? List.of() : activeProfiles;
        Path rootPom = projectRoot.resolve(POM_FILE);
        if (!Files.isRegularFile(rootPom)) {
            // No POM: a Gradle build is the other way an AEM reactor is expressed. The Maven branch
            // below is untouched, so a tree that has a POM keeps discovering exactly as before.
            return discoverGradleProject(projectRoot.toAbsolutePath().normalize());
        }

        List<ModuleDescriptor> modules = new ArrayList<>();
        Map<Path, Model> modelsByPath = new LinkedHashMap<>();
        Set<Path> visited = new HashSet<>();

        Deque<Path> queue = new ArrayDeque<>();
        queue.add(rootPom);

        while (!queue.isEmpty()) {
            Path pomPath = queue.poll();
            if (!visited.add(pomPath.toAbsolutePath().normalize())) {
                continue;
            }
            Model model = readModel(pomPath);
            modelsByPath.put(pomPath.toAbsolutePath().normalize(), model);

            Path moduleDirectory = pomPath.getParent();
            List<String> modelModules = collectModules(model);
            collectChildModulePoms(modelModules, moduleDirectory, queue);

            modules.add(buildDescriptor(model, pomPath, moduleDirectory, modelModules));
        }

        List<CloudConfigDescriptor> cloudConfigs = cloudConfigEngine.discover(projectRoot);
        return new DiscoveryResult(List.copyOf(modules), cloudConfigs, Map.copyOf(modelsByPath));
    }

    /**
     * Module discovery for a Gradle tree: {@code settings.gradle(.kts)} names the root project and
     * its included projects, and each project's directory is turned into the same
     * {@link ModuleDescriptor} a POM would produce.
     */
    private DiscoveryResult discoverGradleProject(Path projectRoot) {
        Path settings = Files.isRegularFile(projectRoot.resolve(SETTINGS_GRADLE_KTS))
                ? projectRoot.resolve(SETTINGS_GRADLE_KTS)
                : projectRoot.resolve(SETTINGS_GRADLE);
        if (!Files.isRegularFile(settings)) {
            throw new IllegalArgumentException("No root " + POM_FILE + " and no " + SETTINGS_GRADLE_KTS
                    + " (or " + SETTINGS_GRADLE + ") found under " + projectRoot
                    + ": the analyser needs a Maven reactor or a Gradle settings file to find modules");
        }

        String settingsText;
        try {
            settingsText = stripComments(Files.readString(settings));
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read " + settings + ": " + e.getMessage(), e);
        }

        String rootName = firstMatch(ROOT_PROJECT_NAME, settingsText,
                projectRoot.getFileName() == null ? "project" : projectRoot.getFileName().toString());
        List<String> included = includedProjects(settingsText);
        Map<String, String> directoryOverrides = projectDirectoryOverrides(settingsText);

        List<ModuleDescriptor> modules = new ArrayList<>();
        Set<Path> seen = new HashSet<>();
        seen.add(projectRoot);
        modules.add(gradleDescriptor(projectRoot, rootName, null, !included.isEmpty()));

        for (String projectPath : included) {
            String key = projectPath.substring(1);
            Path directory = projectRoot.resolve(directoryOverrides.getOrDefault(key,
                    key.replace(':', '/'))).toAbsolutePath().normalize();
            if (!Files.isDirectory(directory) || !seen.add(directory)) {
                continue;
            }
            String artifactId = key.substring(key.lastIndexOf(':') + 1);
            modules.add(gradleDescriptor(directory, artifactId, rootName, false));
        }

        return new DiscoveryResult(List.copyOf(modules), cloudConfigEngine.discover(projectRoot), Map.of());
    }

    /**
     * The descriptor for one Gradle project. There is no build descriptor to read module metadata
     * from, so the packaging is inferred from the tree: a project that includes others is an
     * aggregator, a project with {@code src/main/content/jcr_root} is a content package, anything
     * else is a jar. {@code pomPath} stays {@code null}, which every consumer already tolerates.
     */
    private ModuleDescriptor gradleDescriptor(Path directory, String artifactId, String parentArtifactId,
                                              boolean hasModules) {
        boolean contentPackage = Files.isDirectory(directory.resolve("src/main/content/jcr_root"));
        String packaging = hasModules ? "pom" : contentPackage ? "content-package" : "jar";
        String buildText = readText(directory.resolve(BUILD_GRADLE_KTS))
                + readText(directory.resolve(BUILD_GRADLE));

        List<OsgiConfigScanner.DiscoveredConfig> configs = inventory != null && !inventory.isEmpty()
                ? osgiConfigScanner.scanModule(inventory, directory, diagnostics)
                : osgiConfigScanner.scanModule(directory, diagnostics);
        Set<Path> configPaths = new LinkedHashSet<>();
        configs.forEach(config -> configPaths.add(config.absolutePath()));

        boolean hasBndPlugin = Files.isRegularFile(directory.resolve("bnd.bnd"))
                || buildText.contains("biz.aQute.bnd");
        boolean hasFilters = Files.isRegularFile(
                directory.resolve("src/main/content/META-INF/vault/filter.xml"));
        boolean dependsOnAemSdk = buildText.contains(AEM_SDK_API) || buildText.contains(UBER_JAR);

        ModuleClassification classification = classifier.classify(new ModuleClassifier.ClassificationInput(
                artifactId, packaging, directory, hasModules,
                FileVaultPluginConfig.fromPluginConfiguration(artifactId, null),
                !configPaths.isEmpty(),
                hasBndPlugin,
                hasFilters,
                dependsOnAemSdk));

        return new ModuleDescriptor(
                artifactId,
                null,
                packaging,
                directory,
                null,
                classification,
                parentArtifactId,
                hasModules,
                configPaths,
                Set.of(),
                bundleSymbolicNameFromBndFile(directory));
    }

    /** The {@code include(...)} arguments in a settings file, as project paths ({@code ":ui.apps"}). */
    private static List<String> includedProjects(String settingsText) {
        Set<String> included = new LinkedHashSet<>();
        Matcher include = INCLUDE_CALL.matcher(settingsText);
        while (include.find()) {
            String arguments = include.group(1) != null ? include.group(1) : include.group(2);
            Matcher quoted = QUOTED.matcher(arguments);
            while (quoted.find()) {
                String path = quoted.group(1).strip();
                if (path.startsWith(":")) {
                    included.add(path);
                }
            }
        }
        return List.copyOf(included);
    }

    /** {@code project(":ui.apps").projectDir = file("modules/ui.apps")} remaps an included project. */
    private static Map<String, String> projectDirectoryOverrides(String settingsText) {
        Map<String, String> overrides = new LinkedHashMap<>();
        Matcher matcher = PROJECT_DIR_OVERRIDE.matcher(settingsText);
        while (matcher.find()) {
            overrides.put(matcher.group(1), matcher.group(2));
        }
        return overrides;
    }

    /** Removes comments so a commented-out {@code include} is not discovered as a module. */
    private static String stripComments(String settingsText) {
        return LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(settingsText).replaceAll("")).replaceAll("");
    }

    private static String firstMatch(Pattern pattern, String text, String fallback) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : fallback;
    }

    private static String readText(Path file) {
        if (!Files.isRegularFile(file)) {
            return "";
        }
        try {
            return Files.readString(file);
        } catch (IOException unreadable) {
            return "";
        }
    }

    private Model readModel(Path pomPath) {
        try {
            return modelReader.read(pomPath.toFile(), Map.of(ModelReader.IS_STRICT, false));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to parse POM " + pomPath + ": " + e.getMessage(), e);
        }
    }

    private void collectChildModulePoms(List<String> modelModules, Path moduleDirectory, Deque<Path> queue) {
        for (String module : modelModules) {
            Path childDir = moduleDirectory.resolve(module).normalize();
            Path childPom = Files.isRegularFile(childDir.resolve(POM_FILE))
                    ? childDir.resolve(POM_FILE)
                    : childDir;
            if (Files.isRegularFile(childPom)) {
                queue.add(childPom);
            }
        }
    }

    /**
     * Collects the effective module list using Maven profile semantics: explicitly activated
     * profiles win, and {@code activeByDefault} profiles are ignored for this POM as soon as any
     * profile of the same POM is activated explicitly.
     */
    private List<String> collectModules(Model model) {
        Set<String> modules = new java.util.LinkedHashSet<>(model.getModules());
        List<Profile> profiles = model.getProfiles();
        if (profiles == null || profiles.isEmpty()) {
            return List.copyOf(modules);
        }

        Set<String> requested = activeProfiles == null ? Set.of() : Set.copyOf(activeProfiles);
        boolean anyExplicitlyActivated = profiles.stream().anyMatch(p -> requested.contains(p.getId()));

        for (Profile profile : profiles) {
            boolean explicitlyActivated = requested.contains(profile.getId());
            boolean activeByDefault = profile.getActivation() != null
                    && profile.getActivation().isActiveByDefault();
            if (explicitlyActivated || (activeByDefault && !anyExplicitlyActivated)) {
                modules.addAll(profile.getModules());
            }
        }
        return List.copyOf(modules);
    }

    private ModuleDescriptor buildDescriptor(Model model, Path pomPath, Path moduleDirectory,
                                             List<String> modelModules) {
        String artifactId = model.getArtifactId() != null ? model.getArtifactId() : moduleDirectory.getFileName().toString();
        String packaging = model.getPackaging() != null ? model.getPackaging() : "jar";
        String groupId = model.getGroupId();
        if (groupId == null && model.getParent() != null) {
            groupId = model.getParent().getGroupId();
        }

        FileVaultPluginConfig fvConfig = findPlugin(model, FILEVAULT_PLUGIN_ARTIFACT)
                .map(p -> FileVaultPluginConfig.fromPluginConfiguration(artifactId, p.getConfiguration()))
                .orElseGet(() -> FileVaultPluginConfig.fromPluginConfiguration(artifactId, null));
        boolean hasBndPlugin = findPlugin(model, BND_PLUGIN_ARTIFACT).isPresent()
                || findPlugin(model, BUNDLE_PLUGIN_ARTIFACT).isPresent()
                || Files.isRegularFile(moduleDirectory.resolve("bnd.bnd"));
        boolean hasFilters = (model.getBuild() != null && !model.getBuild().getFilters().isEmpty())
                || Files.isRegularFile(moduleDirectory.resolve("src/main/content/META-INF/vault/filter.xml"));
        boolean dependsOnAemSdk = model.getDependencies().stream().anyMatch(d ->
                        AEM_SDK_API.equals(d.getArtifactId()) || UBER_JAR.equals(d.getArtifactId()))
                || (model.getDependencyManagement() != null && model.getDependencyManagement().getDependencies().stream()
                        .anyMatch(d -> AEM_SDK_API.equals(d.getArtifactId()) || UBER_JAR.equals(d.getArtifactId())));

        List<OsgiConfigScanner.DiscoveredConfig> configs = inventory != null && !inventory.isEmpty()
                ? osgiConfigScanner.scanModule(inventory, moduleDirectory, diagnostics)
                : osgiConfigScanner.scanModule(moduleDirectory, diagnostics);
        Set<Path> configPaths = new LinkedHashSet<>();
        configs.forEach(c -> configPaths.add(c.absolutePath()));

        ModuleClassification classification = classifier.classify(new ModuleClassifier.ClassificationInput(
                artifactId, packaging, moduleDirectory,
                !modelModules.isEmpty(),
                fvConfig,
                !configPaths.isEmpty(),
                hasBndPlugin,
                hasFilters,
                dependsOnAemSdk));

        return new ModuleDescriptor(
                artifactId,
                groupId,
                packaging,
                moduleDirectory.toAbsolutePath().normalize(),
                pomPath.toAbsolutePath().normalize(),
                classification,
                model.getParent() == null ? null : model.getParent().getArtifactId(),
                !collectModules(model).isEmpty(),
                configPaths,
                ExportPackageCollector.collect(model, moduleDirectory),
                detectBundleSymbolicName(model, moduleDirectory));
    }

    /**
     * Best-effort Bundle-SymbolicName from {@code bnd.bnd} or the maven-bundle-plugin instructions.
     */
    private String detectBundleSymbolicName(Model model, Path moduleDirectory) {
        String fromBndFile = bundleSymbolicNameFromBndFile(moduleDirectory);
        return fromBndFile != null ? fromBndFile : bundleSymbolicNameFromPlugin(model);
    }

    /** The {@code bnd.bnd} declaration, or {@code null} when the file is absent or does not declare one. */
    private String bundleSymbolicNameFromBndFile(Path moduleDirectory) {
        Path bnd = moduleDirectory.resolve("bnd.bnd");
        if (!Files.isRegularFile(bnd)) {
            return null;
        }
        try {
            for (String line : Files.readAllLines(bnd)) {
                String trimmed = line.strip();
                if (trimmed.startsWith("Bundle-SymbolicName:")) {
                    String value = trimmed.substring("Bundle-SymbolicName:".length()).strip();
                    int directive = value.indexOf(';');
                    if (directive > 0) {
                        value = value.substring(0, directive);
                    }
                    if (!value.isBlank()) {
                        return value;
                    }
                }
            }
        } catch (IOException unreadableBnd) {
            // An unreadable bnd.bnd falls through to the POM instructions below.
        }
        return null;
    }

    /** The bundle-plugin {@code <instructions>} declaration, or {@code null} when absent. */
    private String bundleSymbolicNameFromPlugin(Model model) {
        List<Plugin> plugins = model.getBuild() == null ? List.of() : model.getBuild().getPlugins();
        for (Plugin plugin : plugins) {
            if (plugin.getConfiguration() instanceof Xpp3Dom configuration) {
                Xpp3Dom instructions = configuration.getChild("instructions");
                Xpp3Dom symbolicName = instructions == null
                        ? null
                        : instructions.getChild("Bundle-SymbolicName");
                if (symbolicName != null && symbolicName.getValue() != null
                        && !symbolicName.getValue().isBlank()) {
                    return symbolicName.getValue().strip();
                }
            }
        }
        return null;
    }

    private Optional<Plugin> findPlugin(Model model, String artifactId) {
        List<Plugin> candidates = new ArrayList<>();
        if (model.getBuild() != null) {
            candidates.addAll(model.getBuild().getPlugins());
        }
        for (Profile profile : model.getProfiles()) {
            if (profile.getBuild() != null) {
                candidates.addAll(profile.getBuild().getPlugins());
            }
        }
        return candidates.stream()
                .filter(p -> artifactId.equals(p.getArtifactId()))
                .findFirst();
    }

    @Override
    public void close() {
        // ModelReader holds no persistent resources; kept for symmetric resource handling.
    }

    public record DiscoveryResult(List<ModuleDescriptor> modules,
                                  List<CloudConfigDescriptor> cloudConfigs,
                                  Map<Path, Model> modelsByPath) {
    }
}
