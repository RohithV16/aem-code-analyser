package io.github.rohithv16.aem.analyser.core.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code --timeout} is a budget for the whole run, not just the Java parse loop. A run that exceeds it
 * must fail as incomplete and name the phase; returning a partial report as a normal gate verdict is
 * indistinguishable from a complete scan (#136).
 */
class AnalysisTimeoutTest {

    @TempDir
    Path root;

    @Test
    void anExpiredBudgetFailsTheRunAndNamesThePhase() throws Exception {
        Files.writeString(root.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><artifactId>fixture</artifactId>"
                        + "<packaging>pom</packaging><modules><module>core</module></modules></project>");
        Path core = Files.createDirectories(root.resolve("core"));
        Files.writeString(core.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion>"
                        + "<parent><groupId>com.example</groupId><artifactId>fixture</artifactId>"
                        + "<version>1.0.0</version></parent>"
                        + "<artifactId>fixture.core</artifactId><packaging>jar</packaging></project>");
        Path sources = Files.createDirectories(core.resolve("src/main/java/com/example"));
        Files.writeString(sources.resolve("One.java"),
                "package com.example;\npublic class One {\n    void run() { }\n}\n");

        AnalysisContext context = AnalysisContext.builder(root).timeoutMillis(1).build();

        AnalysisException failure = assertThrows(AnalysisException.class,
                () -> new DefaultAemCodeAnalyser().analyze(context));

        assertTrue(failure.getMessage().contains("did not complete"), failure.getMessage());
        assertTrue(failure.getMessage().contains("--timeout"), failure.getMessage());
        assertTrue(failure.getMessage().contains("expired during"), failure.getMessage());
        assertNull(failure.getCause(), "an incomplete run is a verdict, not an analyser crash");
    }
}
