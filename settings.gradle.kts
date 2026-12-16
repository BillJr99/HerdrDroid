pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    resolutionStrategy {
        eachPlugin {
            // Resolve Roborazzi from its implementation module, not its plugin marker. CI shards that
            // restored a Gradle home holding a cached "missing" marker failed in configuration
            // without retrying the download; the module coordinate does not depend on that entry.
            if (requested.id.id == "io.github.takahirom.roborazzi") {
                useModule("io.github.takahirom.roborazzi:roborazzi-gradle-plugin:${requested.version}")
            }
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "HerdrDroid"
include(":app")
