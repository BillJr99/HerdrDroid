// Roborazzi comes in through the build script classpath rather than the plugins block. A plugins-block
// lookup that fails on a transient repository error reports only "plugin was not found", which the CI
// test step's scoped retry cannot recognise; a classpath failure prints the "Could not GET ... Received
// status code" chain that it retries on.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("io.github.takahirom.roborazzi:roborazzi-gradle-plugin:1.29.0")
    }
}
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20" apply false
}
