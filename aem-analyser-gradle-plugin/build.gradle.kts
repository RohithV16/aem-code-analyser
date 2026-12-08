import org.gradle.api.publish.maven.MavenPublication

plugins {
    `java-gradle-plugin`
    `maven-publish`
}

group = "io.github.rohithv16"

/**
 * The site's version.yml is the release coordinate the README quotes: the release job rewrites
 * `current:` before it publishes, so the plugin version and the documented version cannot drift.
 * `-Pversion=<release>` overrides it; the release workflow passes it explicitly.
 */
val documentedVersion: Provider<String> = providers.fileContents(
        layout.projectDirectory.file("../docs/_data/version.yml"))
    .asText
    .map { text ->
        Regex("(?m)^current:\\s*(\\S+)").find(text)?.groupValues?.get(1)
            ?: throw GradleException("docs/_data/version.yml has no 'current:' line")
    }

version = providers.gradleProperty("version").orElse(documentedVersion).get()

/**
 * The core the plugin drives in-process. A source checkout links against the reactor's version,
 * which `scripts/run-gradle-plugin-check.sh` installs first. Release CI passes `-Pversion` and has
 * already bumped the reactor POM to the released number, so the published POM names the released
 * core — never a SNAPSHOT behind a release coordinate.
 */
val reactorVersion: Provider<String> = providers.fileContents(
        layout.projectDirectory.file("../pom.xml"))
    .asText
    .map { pom ->
        Regex("<version>\\s*([^<\\s]+)\\s*</version>").find(pom)?.groupValues?.get(1)
            ?: throw GradleException("cannot read the reactor version from ../pom.xml")
    }

val coreVersion = providers.gradleProperty("aemCoreVersion")
    .orElse(providers.gradleProperty("version"))
    .orElse(reactorVersion)
    .get()

repositories {
    mavenLocal()
    mavenCentral()
    gradlePluginPortal()
}

dependencies {
    // The plugin drives the core API in-process: no `java -jar`, so Gradle can cache the task on
    // the project tree instead of shelling out to a process it cannot introspect.
    implementation("io.github.rohithv16:aem-analyser-core:$coreVersion")

    testImplementation(gradleTestKit())
    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

gradlePlugin {
    plugins {
        create("aemAnalyser") {
            id = "io.github.rohithv16.aem-analyser"
            implementationClass = "io.github.rohithv16.aem.analyser.gradle.AemAnalyserPlugin"
            displayName = "AEM Code Analyser"
            description = "Cross-module AEM static analysis as a cacheable Gradle task."
        }
    }
}

// `java-gradle-plugin` creates two publications as soon as `maven-publish` is applied: the plugin
// artifact (`pluginMaven`) and the marker (`aemAnalyserPluginMarkerMaven`) that
// `plugins { id("io.github.rohithv16.aem-analyser") version "..." }` resolves. Both must ship.
publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("AEM Code Analyser Gradle plugin")
            description.set("Cross-module AEM static analysis as a cacheable Gradle task.")
            url.set("https://github.com/RohithV16/aem-code-analyser")
            licenses {
                license {
                    name.set("Apache License, Version 2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    distribution.set("repo")
                }
            }
            developers {
                developer {
                    id.set("RohithV16")
                    name.set("Rohith V")
                    url.set("https://github.com/RohithV16")
                }
            }
            scm {
                connection.set("scm:git:https://github.com/RohithV16/aem-code-analyser.git")
                developerConnection.set("scm:git:ssh://git@github.com/RohithV16/aem-code-analyser.git")
                url.set("https://github.com/RohithV16/aem-code-analyser")
            }
        }
    }
    repositories {
        maven {
            name = "GitHubPackages"
            // GitHub's Maven registry authenticates every read, so a consumer needs a token even
            // for these public coordinates. The URL is overridable so the proof script can publish
            // into a throwaway file:// repository without a token (file repositories reject
            // credentials, hence the scheme check).
            val gprUrl = uri(providers.gradleProperty("gpr.url")
                .getOrElse("https://maven.pkg.github.com/RohithV16/aem-code-analyser"))
            url = gprUrl
            if (gprUrl.scheme?.startsWith("http") == true) {
                credentials {
                    username = providers.gradleProperty("gpr.user")
                        .orElse(providers.environmentVariable("GITHUB_ACTOR")).orNull
                    password = providers.gradleProperty("gpr.key")
                        .orElse(providers.environmentVariable("GITHUB_TOKEN")).orNull
                }
            }
        }
    }
}

tasks.test {
    useJUnitPlatform()
    // Gradle's distribution ships javaparser 3.17.0, which lands on the test JVM's flat classpath
    // ahead of the 3.28.2 the analyser compiles against (its `LanguageLevel.JAVA_21` did not exist
    // in 3.17). Tests that drive the core API directly — the baseline fingerprints — need the
    // pinned version to win. The plugin's own classloader in a real build is isolated, so this is
    // a test-only concern.
    classpath = classpath.filter { !it.name.startsWith("javaparser-core-3.17") }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:all")
}
