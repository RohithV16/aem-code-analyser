package io.github.rohithv16.aem.analyser.core.export;

/**
 * Supported export formats.
 *
 * <p>Every file format carries the canonical file name its document is written under by default.
 * The CLI uses it to decide which format an explicit {@code -o path.json} refers to: three formats
 * share the {@code .json} extension (JSON, SONAR, GITLAB), so the extension alone cannot identify
 * the requested document — the file name can.
 */
public enum ReportFormat {
    /** GitHub code scanning: {@code aem-analyser.sarif}. */
    SARIF("aem-analyser.sarif"),
    /** SonarQube external issues: {@code sonar-aem-analyser-report.json}. */
    SONAR("sonar-aem-analyser-report.json"),
    /** stdout; no file name. */
    CONSOLE(null),
    /** Standalone dashboard: {@code aem-analyser-report.html}. */
    HTML("aem-analyser-report.html"),
    /** CI annotations: {@code github-annotations.txt}. */
    GITHUB("github-annotations.txt"),
    /** GitLab Code Quality: {@code gitlab-code-quality.json}. */
    GITLAB("gitlab-code-quality.json"),
    /** Azure Pipelines logging commands: {@code azure-pipelines.log}. */
    AZURE("azure-pipelines.log"),
    /** Neutral machine-readable document (#36): {@code aem-analyser-report.json}. */
    JSON("aem-analyser-report.json"),
    /** Compiler-style one line per finding (#53): {@code aem-analyser.txt}. */
    TEXT("aem-analyser.txt"),
    /** JUnit XML for CI test tabs (#43): {@code aem-analyser-junit.xml}. */
    JUNIT("aem-analyser-junit.xml");

    private final String defaultFileName;

    ReportFormat(String defaultFileName) {
        this.defaultFileName = defaultFileName;
    }

    /** The file name this format is written under when {@code -o} names a directory. */
    public String defaultFileName() {
        return defaultFileName;
    }
}
