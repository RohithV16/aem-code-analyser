package io.github.rohithv16.aem.analyser.core.api;

import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import io.github.rohithv16.aem.analyser.core.model.report.Violation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code --changed-only} is a <em>report</em> scope, not a parse scope.
 *
 * <p>Narrowing the parse to the changed files made the run answer questions about those files from a
 * partial graph: an HTL template that references a model in an unchanged Java file was reported as
 * referencing a class that does not exist ({@link RuleId#AEM_DEAD_004}, a hard error), and a
 * component whose {@code configurationPid} is folded from an unchanged constants class no longer
 * bound its configuration. A scoped run has to agree with a full run about every file it reports.
 */
class ChangedOnlyScopeTest {

    @TempDir
    Path projectRoot;

    private Path write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private static final String HERO = "ui.apps/src/main/content/jcr_root/apps/example/components/hero/hero.html";
    private static final String CARD_MODEL =
            "core/src/main/java/com/example/models/CardModel.java";

    private void writeProject() throws Exception {
        write("pom.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>scope-fixture</artifactId>
                  <version>1.0.0-SNAPSHOT</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>core</module>
                    <module>ui.apps</module>
                  </modules>
                </project>
                """);
        write("core/pom.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>com.example</groupId>
                    <artifactId>scope-fixture</artifactId>
                    <version>1.0.0-SNAPSHOT</version>
                  </parent>
                  <artifactId>scope-fixture-core</artifactId>
                  <packaging>bundle</packaging>
                </project>
                """);
        write("ui.apps/pom.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>com.example</groupId>
                    <artifactId>scope-fixture</artifactId>
                    <version>1.0.0-SNAPSHOT</version>
                  </parent>
                  <artifactId>scope-fixture-ui.apps</artifactId>
                  <packaging>content-package</packaging>
                </project>
                """);
        // Unchanged Java file the changed template references by fully-qualified name.
        write("core/src/main/java/com/example/models/HeroModel.java", """
                package com.example.models;
                import org.apache.sling.api.resource.Resource;
                import org.apache.sling.models.annotations.Model;
                @Model(adaptables = Resource.class)
                public class HeroModel {
                    public String getHeadline() {
                        return "hero";
                    }
                }
                """);
        // An unused model: a finding in an unchanged file, i.e. one the scope withholds.
        write(CARD_MODEL, """
                package com.example.models;
                import org.apache.sling.api.resource.Resource;
                import org.apache.sling.models.annotations.Model;
                @Model(adaptables = Resource.class)
                public class CardModel {
                    public String getLabel() {
                        return "card";
                    }
                }
                """);
        write(HERO, """
                <div data-sly-use.model="com.example.models.HeroModel">${model.headline}</div>
                """);
    }

    private AnalysisReport analyze(Set<String> changedFiles) throws AnalysisException {
        return new DefaultAemCodeAnalyser().analyze(AnalysisContext.builder(projectRoot)
                .enableSonar(false)
                .changedFiles(changedFiles)
                .build());
    }

    private static List<String> findingsIn(AnalysisReport report, String pathSuffix) {
        return report.violations().stream()
                .filter(v -> v.filePath().replace('\\', '/').endsWith(pathSuffix))
                .map(v -> v.ruleId() + ":" + v.region().startLine())
                .sorted()
                .toList();
    }

    @Test
    void aScopedRunDoesNotInventFindingsInTheFileItReports() throws Exception {
        writeProject();

        AnalysisReport full = analyze(Set.of());
        AnalysisReport scoped = analyze(Set.of(HERO));

        assertTrue(full.violations().stream().noneMatch(v -> RuleId.AEM_DEAD_004.id().equals(v.ruleId())),
                () -> "fixture must be clean on the full run: " + messages(full));
        assertEquals(findingsIn(full, HERO), findingsIn(scoped, HERO),
                "the changed template must be reported exactly as a full scan reports it");
        assertTrue(scoped.violations().stream().noneMatch(v -> RuleId.AEM_DEAD_004.id().equals(v.ruleId())),
                () -> "a scoped run parsed only the template, so the model class it references looked"
                        + " missing: " + messages(scoped));
    }

    @Test
    void aScopedRunWithholdsUnchangedFileFindingsAndSaysHowMany() throws Exception {
        writeProject();

        AnalysisReport full = analyze(Set.of());
        AnalysisReport scoped = analyze(Set.of(HERO));

        assertTrue(findingsIn(full, "CardModel.java").stream()
                        .anyMatch(f -> f.startsWith(RuleId.AEM_DEAD_003B.id())),
                () -> "full run must report the unused model: " + messages(full));
        assertFalse(findingsIn(scoped, "CardModel.java").stream()
                        .anyMatch(f -> f.startsWith(RuleId.AEM_DEAD_003B.id())),
                () -> "a finding outside the changed set must not be reported: " + messages(scoped));
        assertTrue(scoped.scopedOutViolations() >= 1,
                "the run must say how many findings the scope withheld, got "
                        + scoped.scopedOutViolations());
    }

    @Test
    void aScopedRunReusesTheEntriesAFullRunWrote() throws Exception {
        writeProject();
        AnalysisReport full = analyze(Set.of());
        assertTrue(full.cacheSummary().endsWith("misses") || full.cacheSummary().endsWith("miss"),
                () -> "the first run must miss: " + full.cacheSummary());

        // A scoped run parses the same tree, so its parse keys (content + path + the project's
        // constants) must match what the full run stored: no re-parse, and no second copy of every
        // entry under a narrower constants digest.
        AnalysisReport scoped = analyze(Set.of("core/src/main/java/com/example/models/HeroModel.java"));
        assertEquals(0, misses(scoped), () -> "a scoped run must reuse the full run's entries: "
                + scoped.cacheSummary());
    }

    private static int misses(AnalysisReport report) {
        String summary = report.cacheSummary();
        int slash = summary.indexOf('/');
        String tail = summary.substring(slash + 1).trim();
        return Integer.parseInt(tail.substring(0, tail.indexOf(' ')));
    }

    private static String messages(AnalysisReport report) {
        return report.violations().stream()
                .map(Violation::ruleId)
                .reduce("", (a, b) -> a + " " + b);
    }
}
