plugins {
    id("io.github.rohithv16.aem-analyser")
}

// Same analysis scope as the CLI (`--no-sonar`) and the Maven run
// (`-Daem-analyser.enableSonar=false`): the three verdicts must differ only in the entry point.
aemAnalyser {
    enableSonar = false
}
