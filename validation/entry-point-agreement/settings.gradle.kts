/*
 * The plugin is consumed from the checkout: `scripts/run-entry-point-agreement.sh` copies this
 * fixture elsewhere and rewrites the includeBuild path, so both an in-place run and the proof work.
 */
pluginManagement {
    repositories {
        mavenLocal()
        gradlePluginPortal()
    }
    includeBuild("../../aem-analyser-gradle-plugin")
}

rootProject.name = "aem-analyser-entry-point-agreement"
