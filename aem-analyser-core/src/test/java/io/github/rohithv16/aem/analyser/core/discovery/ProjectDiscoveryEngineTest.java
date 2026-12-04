package io.github.rohithv16.aem.analyser.core.discovery;

import io.github.rohithv16.aem.analyser.core.model.discovery.ModuleDescriptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectDiscoveryEngineTest {

    @TempDir
    Path root;

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void reactor() throws Exception {
        write("pom.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>root</artifactId>
                  <version>1.0.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>child-b</module>
                  </modules>
                  <profiles>
                    <profile>
                      <id>default-extras</id>
                      <activation><activeByDefault>true</activeByDefault></activation>
                      <modules><module>child-a</module></modules>
                    </profile>
                    <profile>
                      <id>other</id>
                    </profile>
                  </profiles>
                </project>
                """);
        write("child-a/pom.xml", childPom("child-a"));
        write("child-b/pom.xml", childPom("child-b"));
    }

    private String childPom(String artifactId) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>com.example</groupId>
                    <artifactId>root</artifactId>
                    <version>1.0.0</version>
                  </parent>
                  <artifactId>%s</artifactId>
                  <packaging>jar</packaging>
                </project>
                """.formatted(artifactId);
    }

    private Set<String> discoveredArtifacts(List<String> profiles) throws Exception {
        try (ProjectDiscoveryEngine engine = new ProjectDiscoveryEngine()) {
            return engine.discover(root, profiles).modules().stream()
                    .map(ModuleDescriptor::artifactId)
                    .collect(Collectors.toSet());
        }
    }

    @Test
    void activeByDefaultProfileModuleIsIncludedWhenNoProfileIsRequested() throws Exception {
        reactor();

        Set<String> artifacts = discoveredArtifacts(List.of());

        assertTrue(artifacts.containsAll(Set.of("root", "child-a", "child-b")), artifacts::toString);
    }

    @Test
    void explicitlyActivatingAnotherProfileDisablesActiveByDefault() throws Exception {
        reactor();

        Set<String> artifacts = discoveredArtifacts(List.of("other"));

        assertTrue(artifacts.containsAll(Set.of("root", "child-b")), artifacts::toString);
        assertFalse(artifacts.contains("child-a"), () -> "activeByDefault module must be disabled: " + artifacts);
    }

    @Test
    void discoversAGradleProjectThatHasNoRootPom() throws Exception {
        write("settings.gradle.kts", """
                rootProject.name = "gonly"
                include(":core", ":ui.apps")
                include(":all")
                project(":ui.apps").projectDir = file("modules/ui.apps")
                includeBuild("../aem-analyser-gradle-plugin")
                // include(":ghost")
                """);
        write("build.gradle.kts", "plugins { java }\n");
        write("core/build.gradle.kts", "plugins { java }\n");
        write("modules/ui.apps/build.gradle.kts", "plugins { java }\n");
        write("modules/ui.apps/src/main/content/jcr_root/apps/example/.content.xml", "<jcr:root/>\n");
        write("all/build.gradle.kts", "\n");

        try (ProjectDiscoveryEngine engine = new ProjectDiscoveryEngine()) {
            List<ModuleDescriptor> modules = engine.discover(root, List.of()).modules();
            Set<String> artifacts = modules.stream().map(ModuleDescriptor::artifactId)
                    .collect(Collectors.toSet());

            assertTrue(artifacts.containsAll(Set.of("gonly", "core", "ui.apps", "all")), artifacts::toString);
            assertFalse(artifacts.contains("ghost"), artifacts::toString);

            ModuleDescriptor rootModule = modules.get(0);
            assertEquals("pom", rootModule.packaging());
            assertTrue(rootModule.hasModules());

            ModuleDescriptor apps = modules.stream()
                    .filter(module -> module.artifactId().equals("ui.apps")).findFirst().orElseThrow();
            assertEquals("content-package", apps.packaging());
            assertEquals(root.resolve("modules/ui.apps"), apps.moduleDirectory());
            assertNull(apps.pomPath(), "a Gradle module has no POM");
            assertTrue(modules.stream().allMatch(module -> module.pomPath() == null),
                    "Gradle discovery must not fabricate POM paths");
        }
    }

    @Test
    void aRootPomStillWinsOverGradleSettings() throws Exception {
        reactor();
        write("settings.gradle.kts", """
                rootProject.name = "root"
                include(":gradle-only")
                """);

        Set<String> artifacts = discoveredArtifacts(List.of());

        assertTrue(artifacts.containsAll(Set.of("root", "child-b")), artifacts::toString);
        assertFalse(artifacts.contains("gradle-only"),
                () -> "the Maven path must not read settings.gradle.kts: " + artifacts);
    }

    @Test
    void neitherPomNorSettingsNamesBothCandidates() {
        IllegalArgumentException failure = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> discoveredArtifacts(List.of()));

        assertTrue(failure.getMessage().contains("pom.xml"), failure::getMessage);
        assertTrue(failure.getMessage().contains("settings.gradle.kts"), failure::getMessage);
    }

    @Test
    void groovySettingsIncludesAreParsed() throws Exception {
        write("settings.gradle", "rootProject.name = 'groovy-project'\ninclude ':bundle', ':content'\n");
        write("bundle/build.gradle", "plugins { id 'java' }\n");
        write("content/build.gradle", "\n");

        Set<String> artifacts = discoveredArtifacts(List.of());

        assertTrue(artifacts.containsAll(Set.of("groovy-project", "bundle", "content")), artifacts::toString);
    }
}
