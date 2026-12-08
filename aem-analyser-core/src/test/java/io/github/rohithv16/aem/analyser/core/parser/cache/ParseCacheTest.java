package io.github.rohithv16.aem.analyser.core.parser.cache;

import io.github.rohithv16.aem.analyser.core.api.AnalysisContext;
import io.github.rohithv16.aem.analyser.core.api.DefaultAemCodeAnalyser;
import io.github.rohithv16.aem.analyser.core.export.SarifReportExporter;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import io.github.rohithv16.aem.analyser.core.model.report.RuleId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #61: an unchanged file is parsed once per machine, rules still see the whole graph, and a cold
 * rerun is byte-identical to a warm one.
 */
class ParseCacheTest {

    @TempDir
    Path projectRoot;

    private Path write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private void writeProject() throws Exception {
        write("pom.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>cache-fixture</artifactId>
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
                    <artifactId>cache-fixture</artifactId>
                    <version>1.0.0-SNAPSHOT</version>
                  </parent>
                  <artifactId>cache-fixture-core</artifactId>
                  <packaging>jar</packaging>
                </project>
                """);
        write("ui.apps/pom.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>com.example</groupId>
                    <artifactId>cache-fixture</artifactId>
                    <version>1.0.0-SNAPSHOT</version>
                  </parent>
                  <artifactId>cache-fixture-ui.apps</artifactId>
                  <packaging>content-package</packaging>
                </project>
                """);

        // An unused OSGi service: its finding needs the whole graph, so it must survive a cache hit.
        write("core/src/main/java/com/example/services/DeadService.java", """
                package com.example.services;
                public interface DeadService {
                    void execute();
                }
                """);
        write("core/src/main/java/com/example/services/impl/DeadServiceImpl.java", """
                package com.example.services.impl;
                import com.example.services.DeadService;
                import org.osgi.service.component.annotations.Component;
                @Component(service = DeadService.class, immediate = true)
                public class DeadServiceImpl implements DeadService {
                    @Override
                    public void execute() {
                    }
                }
                """);
        write("core/src/main/java/com/example/models/HeroModel.java", """
                package com.example.models;
                public class HeroModel {
                    public String getTitle() {
                        return "hero";
                    }
                }
                """);
        write("ui.apps/src/main/content/jcr_root/apps/example/components/hero/hero.html", """
                <div data-sly-use.model="com.example.models.HeroModel">${model.title}</div>
                """);
        write("ui.apps/src/main/content/jcr_root/apps/example/osgiconfig/config/com.example.services.impl.DeadServiceImpl.cfg.json",
                """
                        {
                          "enabled": true
                        }
                        """);
    }

    private String sarif(AnalysisReport report) throws Exception {
        StringWriter writer = new StringWriter();
        new SarifReportExporter().export(report, writer);
        return writer.toString();
    }

    private AnalysisReport analyze(boolean cache) throws Exception {
        return new DefaultAemCodeAnalyser().analyze(
                AnalysisContext.builder(projectRoot).enableCache(cache).enableSonar(false).build());
    }

    @Test
    void secondRunParsesNothingAndReproducesTheReport() throws Exception {
        writeProject();
        Path cacheDir = projectRoot.resolve("target/aem-analyser/cache/parse-v1");

        AnalysisReport first = analyze(true);
        String firstSarif = sarif(first);
        assertNotNull(first.cacheSummary());
        assertTrue(first.cacheSummary().endsWith("misses") || first.cacheSummary().endsWith("miss"),
                () -> "cold run must miss: " + first.cacheSummary());
        assertTrue(Files.isDirectory(cacheDir), "cold run writes the cache");

        AnalysisReport second = analyze(true);
        assertEquals(0, cacheDirMisses(second), () -> "warm run must parse nothing: " + second.cacheSummary());
        assertEquals(first.violations().size(), second.violations().size());
        assertEquals(firstSarif, sarif(second), "a warm run must be byte-identical to the cold one");

        // Rules still evaluate the whole graph on a hit: the cross-file dead-service finding is there.
        assertTrue(second.violations().stream()
                        .anyMatch(v -> RuleId.AEM_DEAD_003A.id().equals(v.ruleId())),
                () -> "cache hit dropped a cross-file finding: " + second.violations());

        // Deleting the cache reproduces the very first run, byte for byte.
        deleteRecursively(cacheDir);
        AnalysisReport coldAgain = analyze(true);
        assertEquals(firstSarif, sarif(coldAgain));
    }

    @Test
    void editingOneFileMissesExactlyOnce() throws Exception {
        writeProject();
        analyze(true);

        Path model = projectRoot.resolve("core/src/main/java/com/example/models/HeroModel.java");
        Files.writeString(model, Files.readString(model) + System.lineSeparator() + "// edited");

        AnalysisReport afterEdit = analyze(true);
        assertTrue(afterEdit.cacheSummary().endsWith("1 miss"),
                () -> "exactly one file changed: " + afterEdit.cacheSummary());

        AnalysisReport untouched = analyze(true);
        assertEquals(0, cacheDirMisses(untouched));
    }

    @Test
    void editingAProjectConstantInvalidatesEveryParseThatFoldsIt() throws Exception {
        writeProject();
        write("core/src/main/java/com/example/Consts.java", """
                package com.example;
                public final class Consts {
                    public static final String PID = "com.example.bound.pid";
                }
                """);
        write("core/src/main/java/com/example/Bound.java", """
                package com.example;
                import org.osgi.service.component.annotations.Component;
                @Component(configurationPid = Consts.PID, service = Runnable.class)
                public class Bound implements Runnable {
                    @Override
                    public void run() {
                    }
                }
                """);
        write("ui.apps/src/main/content/jcr_root/apps/example/osgiconfig/config/com.example.bound.pid.cfg.json", """
                {
                  "enabled": true
                }
                """);

        AnalysisReport bound = analyze(true);
        assertEquals(0, dead001(bound), () -> "the config binds the component: " + messages(bound));

        // Edit ONLY the constants file: Bound.java stays byte-identical, so its cache key does not
        // change on content alone. The folded PID does, which is what #86 is about.
        Files.writeString(projectRoot.resolve("core/src/main/java/com/example/Consts.java"), """
                package com.example;
                public final class Consts {
                    public static final String PID = "com.example.renamed.pid";
                }
                """);

        AnalysisReport warm = analyze(true);
        AnalysisReport cold = analyze(false);
        assertEquals(1, dead001(warm),
                () -> "a warm cache must see the rename and orphan the old config: " + messages(warm));
        assertEquals(dead001(cold), dead001(warm), "a warm run must agree with --no-cache");
    }

    private long dead001(AnalysisReport report) {
        return report.violations().stream()
                .filter(v -> RuleId.AEM_DEAD_001.id().equals(v.ruleId()))
                .count();
    }

    private static String messages(AnalysisReport report) {
        return report.violations().stream()
                .map(v -> v.ruleId() + " " + v.message())
                .reduce("", (a, b) -> a + "\n  " + b);
    }

    @Test
    void noCacheWritesNothing() throws Exception {
        writeProject();

        AnalysisReport report = analyze(false);

        assertNull(report.cacheSummary());
        assertFalse(Files.exists(projectRoot.resolve("target/aem-analyser/cache")),
                "--no-cache must not leave a cache behind");
        assertTrue(report.violations().stream()
                .anyMatch(v -> RuleId.AEM_DEAD_003A.id().equals(v.ruleId())));
    }

    @Test
    void deletingAnEntryIsAMissNotAFailureAndPruneDropsUnusedEntries() throws Exception {
        writeProject();
        Path cacheDir = projectRoot.resolve("target/aem-analyser/cache/parse-v1");
        analyze(true);
        int populated = jsonEntries(cacheDir);
        assertTrue(populated > 0);

        // Remove one source file: its entry is pruned on the next full run.
        Path model = projectRoot.resolve("core/src/main/java/com/example/models/HeroModel.java");
        Files.delete(model);
        AnalysisReport afterDelete = analyze(true);
        assertNotNull(afterDelete);
        assertTrue(jsonEntries(cacheDir) < populated,
                "entries for removed files must be pruned");

        // A corrupted entry degrades to a miss; the analysis still succeeds and is correct.
        List<Path> entries;
        try (var stream = Files.list(cacheDir)) {
            entries = stream.toList();
        }
        Files.writeString(entries.get(0), "{not json");
        AnalysisReport afterCorruption = analyze(true);
        assertTrue(afterCorruption.cacheSummary().endsWith("1 miss"),
                () -> "a corrupt entry must be re-parsed: " + afterCorruption.cacheSummary());
    }

    private static int cacheDirMisses(AnalysisReport report) {
        String summary = report.cacheSummary();
        assertNotNull(summary);
        int slash = summary.indexOf('/');
        String tail = summary.substring(slash + 1).trim();
        return Integer.parseInt(tail.substring(0, tail.indexOf(' ')));
    }

    @Test
    void identicalBytesAtAnotherPathGetTheirOwnEntry() throws Exception {
        writeProject();
        Path original = projectRoot.resolve("core/src/main/java/com/example/models/HeroModel.java");
        Path copy = projectRoot.resolve("core/src/main/java/com/example/models/copy/HeroModel.java");
        Files.createDirectories(copy.getParent());
        Files.writeString(copy, Files.readString(original));

        Path cacheDir = projectRoot.resolve("target/aem-analyser/cache/parse-v1");
        AnalysisReport cold = analyze(true);
        String coldSarif = sarif(cold);

        List<Path> entries;
        try (var stream = Files.list(cacheDir)) {
            entries = stream.filter(p -> p.getFileName().toString().endsWith(".json")).toList();
        }
        // One entry per (bytes, path): a copy of a file must never be handed the original's parse.
        Set<String> storedPaths = new HashSet<>();
        for (Path entry : entries) {
            storedPaths.add(new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(Files.readString(entry)).path("filePath").asText());
        }
        assertTrue(storedPaths.contains(original.toAbsolutePath().normalize().toString()),
                () -> "missing entry for the original: " + storedPaths);
        assertTrue(storedPaths.contains(copy.toAbsolutePath().normalize().toString()),
                () -> "missing entry for the copy: " + storedPaths);

        AnalysisReport warm = analyze(true);
        assertEquals(0, cacheDirMisses(warm), () -> "the copy must be a hit too: " + warm.cacheSummary());
        assertEquals(coldSarif, sarif(warm), "two paths sharing bytes must not change the report");

        // Point the copy's entry at the original's path: the stored path is part of the identity, so
        // it must be a miss, never a hit that hands back another file's parse.
        deleteRecursively(cacheDir);
        analyze(true);
        // Compare the parsed filePath, not a substring of the raw JSON: a Windows path is stored
        // with escaped backslashes, so a raw contains() never matches there.
        Path copyEntry = null;
        com.fasterxml.jackson.databind.ObjectMapper mapper =
                new com.fasterxml.jackson.databind.ObjectMapper();
        String copyPath = copy.toAbsolutePath().normalize().toString();
        try (var stream = Files.list(cacheDir)) {
            for (Path entry : stream.filter(p -> p.getFileName().toString().endsWith(".json")).toList()) {
                com.fasterxml.jackson.databind.JsonNode json = mapper.readTree(Files.readString(entry));
                if (copyPath.equals(json.path("filePath").asText())) {
                    copyEntry = entry;
                }
            }
        }
        assertNotNull(copyEntry, () -> "no cache entry for " + copyPath);
        // Tamper through the JSON tree for the same reason: rewriting the text would be a no-op on
        // Windows, where the path is escaped.
        com.fasterxml.jackson.databind.node.ObjectNode tampered =
                (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(Files.readString(copyEntry));
        tampered.put("filePath", copyPath.toUpperCase(java.util.Locale.ROOT));
        Files.writeString(copyEntry, mapper.writeValueAsString(tampered));
        AnalysisReport afterTamper = analyze(true);
        assertTrue(cacheDirMisses(afterTamper) >= 1,
                () -> "an entry whose stored path no longer matches must be a miss: "
                        + afterTamper.cacheSummary());
        assertEquals(coldSarif, sarif(afterTamper));
    }

    @Test
    void aWriteNeverLeavesATempFileBehindAndStaleTempsAreSwept() throws Exception {
        writeProject();
        analyze(true);
        Path cacheDir = projectRoot.resolve("target/aem-analyser/cache/parse-v1");
        try (var stream = Files.list(cacheDir)) {
            assertEquals(List.of(), stream.map(p -> p.getFileName().toString())
                            .filter(n -> n.endsWith(".tmp")).toList(),
                    "a completed run must not leave temp files");
        }

        // A crashed writer's temp file: unreadable by design, so it must be swept — but a temp file
        // a sibling process may still be writing stays.
        Path stale = cacheDir.resolve("deadbeef.json.999-1.tmp");
        Path live = cacheDir.resolve("deadbeef.json.999-2.tmp");
        Files.writeString(stale, "{ half written");
        Files.writeString(live, "{ half written");
        Files.setLastModifiedTime(stale, java.nio.file.attribute.FileTime.fromMillis(
                System.currentTimeMillis() - (ParseCache.STALE_TMP_MILLIS + 60_000L)));

        ParseCache cache = ParseCache.at(cacheDir,
                io.github.rohithv16.aem.analyser.core.export.VersionInfo.current(), 10 * 1024 * 1024);
        cache.prune();

        assertFalse(Files.exists(stale), "an abandoned temp file must be swept by prune()");
        assertTrue(Files.exists(live), "a temp file being written right now must survive prune()");
    }

    private static int jsonEntries(Path cacheDir) throws IOException {
        try (var stream = Files.list(cacheDir)) {
            return (int) stream.filter(p -> p.getFileName().toString().endsWith(".json")).count();
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
        }
    }
}
