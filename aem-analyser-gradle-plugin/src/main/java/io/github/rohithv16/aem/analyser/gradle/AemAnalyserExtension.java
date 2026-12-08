package io.github.rohithv16.aem.analyser.gradle;

import javax.inject.Inject;

import org.gradle.api.Project;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/**
 * {@code aemAnalyser { failOn = "WARNING"; enableSonar = false }} — the same three knobs the Maven
 * plugin exposes, deliberately: a project that moves between the two builds must not discover a
 * different gate.
 */
public abstract class AemAnalyserExtension {

    /** Minimum severity that fails the build: {@code NONE}, {@code ERROR}, {@code WARNING}, {@code INFO}. */
    public abstract Property<String> getFailOn();

    /** Whether the SonarJava phase runs. Off halves the runtime on a large tree. */
    public abstract Property<Boolean> getEnableSonar();

    /** Fail only above this many warnings; {@code -1} disables the threshold. */
    public abstract Property<Integer> getMaxWarnings();

    /**
     * Baseline of accepted findings — the same file {@code aem-analyser:check} and the CLI read.
     * Defaults to {@code .aem-analyser-baseline.json} at the project root; the file is optional, and
     * an absent one simply accepts nothing.
     */
    public abstract RegularFileProperty getBaseline();

    @Inject
    public AemAnalyserExtension(Project project) {
        getFailOn().convention("ERROR");
        getEnableSonar().convention(true);
        getMaxWarnings().convention(-1);
        getBaseline().convention(
                project.getLayout().getProjectDirectory().file(".aem-analyser-baseline.json"));
    }
}
