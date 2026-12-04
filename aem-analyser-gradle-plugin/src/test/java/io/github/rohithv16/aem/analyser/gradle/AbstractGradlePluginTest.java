package io.github.rohithv16.aem.analyser.gradle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.io.TempDir;

/**
 * Shared scaffolding for the functional proofs: a throwaway Gradle project, driven through TestKit
 * with this plugin on its classpath, so every test exercises the real plugin application path.
 *
 * <p>None of these tests mock Gradle. The defects they cover are configuration-time and
 * input-tracking defects that only exist in a real build, so a mock could not have caught them.
 */
abstract class AbstractGradlePluginTest {

    @TempDir
    Path projectDir;

    protected void write(String relativePath, String content) throws IOException {
        Path file = projectDir.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    protected BuildResult run(String... arguments) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(arguments)
                .build();
    }

    protected org.gradle.testkit.runner.BuildResult runAndFail(String... arguments) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withPluginClasspath()
                .withArguments(arguments)
                .buildAndFail();
    }
}
