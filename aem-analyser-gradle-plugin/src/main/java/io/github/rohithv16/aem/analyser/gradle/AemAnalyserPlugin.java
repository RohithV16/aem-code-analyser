package io.github.rohithv16.aem.analyser.gradle;

import java.io.IOException;
import java.util.Locale;

import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.gradle.language.base.plugins.LifecycleBasePlugin;

import io.github.rohithv16.aem.analyser.core.config.AnalyserConfig;
import io.github.rohithv16.aem.analyser.core.config.AnalyserConfigLoader;

/**
 * Registers the {@code aemAnalyser} extension and the {@code aemAnalyserCheck} task, and wires the
 * task into {@code check} so a Gradle build fails on findings the way the Maven build does.
 *
 * <p>The task declares the project tree as an input and the reports as outputs, so
 * {@code --build-cache} can replay an unchanged tree and {@code --configuration-cache} does not
 * invalidate. That is the whole reason this exists: a {@code JavaExec} wrapper around the CLI jar
 * declares nothing and can never be {@code UP-TO-DATE}.</p>
 */
public final class AemAnalyserPlugin implements Plugin<Project> {

    /** Extension name, so {@code aemAnalyser { ... }} resolves. */
    public static final String EXTENSION_NAME = "aemAnalyser";

    /** Task name wired into {@code check}. */
    public static final String TASK_NAME = "aemAnalyserCheck";

    @Override
    public void apply(Project project) {
        AemAnalyserExtension extension = project.getExtensions()
                .create(EXTENSION_NAME, AemAnalyserExtension.class, project);
        // The committed gate is the default, so a project that pins `failOn: NONE` in
        // .aem-analyser.yml passes under Gradle exactly as it does under the CLI, while an explicit
        // value in the build script still wins (a convention is only used when nothing was set).
        seedGateFromCommittedConfig(project, extension);

        project.getTasks().register(TASK_NAME, AemAnalyserCheckTask.class, task -> {
            task.setGroup("verification");
            task.setDescription("Analyses the whole AEM project for cross-module defects.");
            task.getProjectDirectory().convention(project.getLayout().getProjectDirectory());
            task.getProjectFiles().from(project.fileTree(project.getProjectDir(), tree -> {
                // Reports are written inside the root build directory, and every subproject writes
                // its classes, jars and generated sources into its own build/. A task whose inputs
                // contain those outputs is never UP-TO-DATE in a multi-module build, so the
                // exclusions are doubled: once anchored at the root and once for nested directories
                // (`build/**` alone only prunes <root>/build).
                tree.exclude("build/**", "**/build/**",
                        ".gradle/**", "**/.gradle/**",
                        "target/**", "**/target/**",
                        "out/**", "**/out/**",
                        ".git/**", "**/.git/**",
                        "node_modules/**", "**/node_modules/**",
                        "**/*.class");
            }));
            task.getOutputDirectory().convention(
                    project.getLayout().getBuildDirectory().dir("aem-analyser"));
            // A missing config file is allowed: a FileCollection simply holds nothing, whereas an
            // @InputFile pointing at an absent path would fail configuration.
            task.getConfigFiles().from(project.file(AnalyserConfigLoader.DEFAULT_FILE));
            // Issue #111: the baseline is seeded from the extension, whose convention is the same
            // `.aem-analyser-baseline.json` the CLI and Maven read. An explicit
            // `aemAnalyser { baseline = file(...) }` replaces it.
            task.getBaselineFile().convention(extension.getBaseline());
            task.getBaselineFiles().from(extension.getBaseline());
            task.getFailOn().convention(extension.getFailOn());
            task.getEnableSonar().convention(extension.getEnableSonar());
            task.getMaxWarnings().convention(extension.getMaxWarnings());
        });

        // `check` only exists once the base lifecycle plugin is applied — java applies it, but a
        // content-only module or an aggregator root usually does not. withPlugin is late and
        // optional: the analyser must never make `gradle help` fail just because it has no `check`,
        // and aemAnalyserCheck stays runnable by name either way.
        project.getPluginManager().withPlugin("base", applied ->
                project.getTasks().named(LifecycleBasePlugin.CHECK_TASK_NAME)
                        .configure(task -> task.dependsOn(TASK_NAME)));
    }

    /**
     * Seeds the extension's conventions from {@code .aem-analyser.yml}. {@code fileContents} is a
     * provider Gradle tracks for the configuration cache as well as for up-to-date checks, so a
     * project that edits the gate reconfigures instead of reusing a stale value.
     */
    private static void seedGateFromCommittedConfig(Project project, AemAnalyserExtension extension) {
        RegularFile configFile = project.getLayout().getProjectDirectory()
                .file(AnalyserConfigLoader.DEFAULT_FILE);
        Provider<String> configText = project.getProviders().fileContents(configFile).getAsText();
        AnalyserConfig committed = configText.map(AemAnalyserPlugin::parseConfig)
                .getOrElse(AnalyserConfig.empty());

        AnalyserConfig.Gate gate = committed.gate();
        if (gate == null || gate.isEmpty()) {
            return;
        }
        if (gate.failOn() != null) {
            extension.getFailOn().convention(gate.failOn().trim().toUpperCase(Locale.ROOT));
        } else if (Boolean.TRUE.equals(gate.failOnWarning())) {
            extension.getFailOn().convention("WARNING");
        }
        if (gate.maxWarnings() != null) {
            extension.getMaxWarnings().convention(gate.maxWarnings());
        }
    }

    private static AnalyserConfig parseConfig(String yaml) {
        try {
            return AnalyserConfigLoader.parse(yaml);
        } catch (IOException e) {
            throw new GradleException("AEM Code Analyser could not read .aem-analyser.yml: "
                    + e.getMessage(), e);
        }
    }
}
