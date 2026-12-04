plugins {
    java
    id("io.github.rohithv16.aem-analyser")
}

version = "1.0.0"
group = "com.example.aem"

repositories {
    mavenCentral()
}

// -PaemFailOn=NONE keeps the proof run green when it only needs the reports. Only set it when the
// property is present: a committed .aem-analyser.yml gate must still be able to decide.
val aemFailOn = providers.gradleProperty("aemFailOn")

aemAnalyser {
    if (aemFailOn.isPresent) {
        failOn = aemFailOn.get()
    }
    enableSonar = false
}
