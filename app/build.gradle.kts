import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.takahirom.roborazzi")
}

// The plugins that the Plugins screen installs on a server. PluginList2233Test checks this list against the app's own.
val appPlugins = listOf("plugins/board", "plugins/cogload", "plugins/advice", "plugins/loop", "plugins/hermes-telegram", "plugins/approvals", "plugins/approval-code", "plugins/approval-queue", "plugins/questions", "plugins/herdr-bridge")
val pluginAssets = layout.buildDirectory.dir("generated/pluginAssets")
val bundlePlugins by tasks.registering(Sync::class) {
    appPlugins.forEach { path ->
        from(rootProject.file(path)) {
            // A program without an ending is a command that the plugin links into ~/.local/bin.
            include("*.py", "user-*", "*.toml", "*.yaml", "README.md")
            into(path.substringAfterLast('/') + "-plugin")
        }
    }
    // Every version of the program files that this repository ever had: an old copy on a server is told from a changed one.
    from(rootProject.file("plugins/shipped.sha256"))
    into(pluginAssets)
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(bundlePlugins) }

android {
    namespace = "com.billmongan.herdrdroid"
    compileSdk = 34
    if (providers.gradleProperty("releaseAcceptance").isPresent) {
        testBuildType = "release"
    }

    defaultConfig {
        applicationId = "com.billmongan.herdrdroid"
        minSdk = 26
        targetSdk = 34
        versionCode = 175
        versionName = "2.3.22"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The Compose UI tests live in src/sharedTest: Robolectric runs them with the unit tests, and an
    // emulator runs the same file as instrumented tests in CI.
    sourceSets {
        getByName("main").assets.srcDir(pluginAssets)
        getByName("test").java.srcDir("src/sharedTest/java")
        getByName("androidTest").java.srcDir("src/sharedTest/java")
        getByName("androidTest").assets.srcDir("src/test/resources/captures")
        getByName("androidTest").assets.srcDir("src/test/resources/release-replays")
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.logging", "stdout")
                // Release Robolectric sandboxes between groups in long runs.
                it.forkEvery = 32L
                // hd236: a red test's message is the work product, so Gradle prints it in full (failed events only).
                it.testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
                // hd235: the bang census writes its before/after list where -PdumpBangs names.
                val dumpBangs = findProperty("dumpBangs") as String?
                if (dumpBangs != null) it.systemProperty("dumpBangs", dumpBangs)
                // Use Maven Central's canonical host for Robolectric's runtime SDK fetches, or the
                // repository named by -Probolectric.repo.url (tools/docker-test passes a mirror).
                val robolectricRepo = (findProperty("robolectric.repo.url") as String?)?.takeIf { it.isNotBlank() }
                it.systemProperty("robolectric.dependency.repo.url", robolectricRepo ?: "https://repo.maven.apache.org/maven2")
                // hd236: a failing assertion's values on the GitHub log, not only in the test report.
                it.testLogging {
                    events = setOf(org.gradle.api.tasks.testing.logging.TestLogEvent.FAILED)
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }

    // The sideload signing key, so every build installs over the last. Its folder is HD_KEYSTORE_DIR
    // when set (build-in-docker.sh mounts a folder kept outside the source there), else keystore/
    // (CI writes it there from the repository's secrets); git ignores both files.
    val keyDir = System.getenv("HD_KEYSTORE_DIR")?.takeIf { it.isNotBlank() }?.let { file(it) } ?: rootProject.file("keystore")
    val signing = Properties().apply {
        val f = File(keyDir, "signing.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    // Without the key (a CI run with no signing secrets), the release APK is built unsigned.
    val hasKey = File(keyDir, "herdrdroid-sideload.jks").exists() && signing.getProperty("storePassword") != null
    signingConfigs {
        create("sideload") {
            storeFile = File(keyDir, "herdrdroid-sideload.jks")
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            // The saved secrets' fingerprint window (1.3.1): 4 hours.
            buildConfigField("int", "VAULT_WINDOW_SECONDS", "14400")
            isMinifyEnabled = false
            signingConfig = if (hasKey) signingConfigs.getByName("sideload") else null
        }
        debug {
            // A short window, so the emulator test can see it expire. Never shipped.
            buildConfigField("int", "VAULT_WINDOW_SECONDS", "180")
            if (hasKey) signingConfig = signingConfigs.getByName("sideload")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/BCKEY.DSA",
                "META-INF/BCKEY.SF",
                "META-INF/*.kotlin_module",
            )
        }
    }
}

dependencies {
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    // Draws the QR code of an authenticator key (2.2.33).
    implementation("com.google.zxing:core:3.5.3")
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.3")
    implementation("com.hierynomus:sshj:0.39.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.slf4j:slf4j-nop:2.0.13")
    testImplementation("junit:junit:4.13.2")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("org.robolectric:robolectric:4.13")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.apache.sshd:sshd-core:2.16.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.29.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.29.0")
}
