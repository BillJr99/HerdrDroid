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
        // Google's mirror of Maven Central, for the Roborazzi test libraries only: they are not in the
        // shared CI dependency cache, and Maven Central answers GitHub runners with HTTP 429 at times.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            content {
                includeGroup("io.github.takahirom.roborazzi")
                includeGroup("com.dropbox.differ")
                includeGroup("org.webjars")
            }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "HerdrDroid"
include(":app")
