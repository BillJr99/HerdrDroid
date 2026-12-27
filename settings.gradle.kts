pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Google's mirror of Maven Central, for the Roborazzi test libraries with their transitive groups and for ZXing
        // only: they are not in the shared CI dependency cache, and Maven Central answers GitHub runners
        // with HTTP 429 at times.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            content {
                includeGroup("io.github.takahirom.roborazzi")
                includeGroup("com.dropbox.differ")
                includeGroup("com.google.zxing")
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
}
rootProject.name = "HerdrDroid"
include(":app")
