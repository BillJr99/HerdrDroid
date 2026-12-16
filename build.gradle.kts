// Roborazzi comes in through the build script classpath rather than the plugins block, so a download
// failure prints the "Could not GET ... Received status code" chain that the CI test step's scoped
// retry recognises (a plugins-block lookup reports only "plugin was not found"). Maven Central answers
// GitHub runners with HTTP 429 at times, and Roborazzi is not in the shared CI dependency cache, so its
// artifacts come first from Google's mirror of Maven Central, then from Google and Maven Central.
buildscript {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            content {
                includeGroup("io.github.takahirom.roborazzi")
                includeGroup("com.dropbox.differ")
                includeGroup("org.webjars")
                includeGroup("org.jetbrains.kotlinx")
                includeGroup("org.jetbrains.kotlin")
                includeGroup("org.sonatype.oss")
                includeGroup("org.jspecify")
            }
        }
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
