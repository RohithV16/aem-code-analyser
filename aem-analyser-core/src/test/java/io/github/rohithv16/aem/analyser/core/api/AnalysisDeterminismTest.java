package io.github.rohithv16.aem.analyser.core.api;

import io.github.rohithv16.aem.analyser.core.export.SarifReportExporter;
import io.github.rohithv16.aem.analyser.core.model.report.AnalysisReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The parse cache is written from a worker pool, so worker count must be invisible in the result:
 * {@code --threads 1} and {@code --threads 8} have to produce byte-identical reports for the same
 * tree, cold and warm.
 */
class AnalysisDeterminismTest {

    @TempDir
    Path projectRoot;

    private void writeProject() throws Exception {
        Files.writeString(projectRoot.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>threads-fixture</artifactId>
                  <version>1.0.0-SNAPSHOT</version>
                  <packaging>pom</packaging>
                  <modules><module>core</module></modules>
                </project>
                """);
        Path core = Files.createDirectories(projectRoot.resolve("core"));
        Files.writeString(core.resolve("pom.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>com.example</groupId>
                    <artifactId>threads-fixture</artifactId>
                    <version>1.0.0-SNAPSHOT</version>
                  </parent>
                  <artifactId>threads-fixture-core</artifactId>
                  <packaging>bundle</packaging>
                </project>
                """);
        Path sources = Files.createDirectories(core.resolve("src/main/java/com/example"));
        // Enough files that the pool actually interleaves, plus two identical bodies so a shared
        // cache entry would show up as a wrong location.
        for (int i = 0; i < 24; i++) {
            Files.writeString(sources.resolve("Dead" + i + ".java"), """
                    package com.example;
                    import org.osgi.service.component.annotations.Component;
                    @Component(service = Runnable.class, immediate = true)
                    public class Dead%d implements Runnable {
                        @Override
                        public void run() {
                        }
                    }
                    """.formatted(i));
        }
        Files.writeString(sources.resolve("Twin.java"), """
                package com.example;
                public class Twin {
                    public String value() {
                        return "same";
                    }
                }
                """);
        Files.writeString(sources.resolve("Twin2.java"), """
                package com.example;
                public class Twin2 {
                    public String value() {
                        return "same";
                    }
                }
                """);
    }

    private String analyze(int threads) throws Exception {
        AnalysisReport report = new DefaultAemCodeAnalyser().analyze(AnalysisContext.builder(projectRoot)
                .threads(threads)
                .enableSonar(false)
                .build());
        StringWriter writer = new StringWriter();
        new SarifReportExporter().export(report, writer);
        return writer.toString();
    }

    @Test
    void workerCountNeverChangesTheReport() throws Exception {
        writeProject();

        String singleThreaded = analyze(1);
        String pooled = analyze(8);
        assertEquals(singleThreaded, pooled, "8 threads must produce the same SARIF as 1");

        // Warm (all cache hits, still written from the pool) must match the cold result too.
        assertEquals(singleThreaded, analyze(8));
        assertEquals(singleThreaded, analyze(1));

        try (var stream = Files.list(projectRoot.resolve("target/aem-analyser/cache/parse-v1"))) {
            assertEquals(java.util.List.of(),
                    stream.map(p -> p.getFileName().toString())
                            .filter(name -> name.endsWith(".tmp")).toList(),
                    "no torn temp files may survive a cold+warm cycle at 8 threads");
        }
    }
}
