import org.jetbrains.kotlin.compose.compiler.gradle.ComposeFeatureFlag
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

val apiBaseUrl = providers.gradleProperty("POMODOROUGH_API_BASE_URL")
    .orElse("https://pomodorough.egigoka.me/api/v1")
val googleServerClientId = providers.gradleProperty("POMODOROUGH_GOOGLE_SERVER_CLIENT_ID")
    .orElse("614768274539-5jrk37jie6415babe51ae4qiupif0m7v.apps.googleusercontent.com")
val sentryDsn = providers.gradleProperty("POMODOROUGH_SENTRY_DSN")
    .orElse(providers.environmentVariable("POMODOROUGH_SENTRY_DSN"))
    .orElse("")
val releaseStoreFile = providers.gradleProperty("POMODOROUGH_RELEASE_STORE_FILE")
    .orElse(providers.environmentVariable("POMODOROUGH_RELEASE_STORE_FILE"))
val releaseStorePassword = providers.gradleProperty("POMODOROUGH_RELEASE_STORE_PASSWORD")
    .orElse(providers.environmentVariable("POMODOROUGH_RELEASE_STORE_PASSWORD"))
val releaseKeyAlias = providers.gradleProperty("POMODOROUGH_RELEASE_KEY_ALIAS")
    .orElse(providers.environmentVariable("POMODOROUGH_RELEASE_KEY_ALIAS"))
val releaseKeyPassword = providers.gradleProperty("POMODOROUGH_RELEASE_KEY_PASSWORD")
    .orElse(providers.environmentVariable("POMODOROUGH_RELEASE_KEY_PASSWORD"))
val releaseSigningValues = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
)
val releaseSigningConfigured = releaseSigningValues.all { it.isPresent }

check(releaseSigningValues.none { it.isPresent } || releaseSigningConfigured) {
    "Set all POMODOROUGH_RELEASE_* signing values or none of them."
}

android {
    namespace = "me.egigoka.pomodorough"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    testBuildType = providers.gradleProperty("pomodorough.testBuildType").orElse("debug").get()
    val requestedTestBuildType = testBuildType

    defaultConfig {
        applicationId = "me.egigoka.pomodorough"
        minSdk = 26
        targetSdk = 36
        versionCode = 74
        versionName = "0.58.0"

        testInstrumentationRunner = if (requestedTestBuildType == "release") {
            "me.egigoka.pomodorough.releaseiroh.ReleaseIrohSmokeInstrumentation"
        } else "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "API_BASE_URL", "\"${apiBaseUrl.get().trimEnd('/')}\"")
        buildConfigField("String", "GOOGLE_SERVER_CLIENT_ID", "\"${googleServerClientId.get()}\"")
        // Empty DSN disables Sentry; never commit a real DSN, pass it via
        // -PPOMODOROUGH_SENTRY_DSN=..., the env var, or ~/.gradle/gradle.properties.
        buildConfigField("String", "SENTRY_DSN", "\"${sentryDsn.get()}\"")
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = file(releaseStoreFile.get())
                storePassword = releaseStorePassword.get()
                keyAlias = releaseKeyAlias.get()
                keyPassword = releaseKeyPassword.get()
            }
        }
    }

    buildTypes {
        debug {
            isPseudoLocalesEnabled = true
        }
        release {
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            testProguardFiles("android-test-proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    // Robolectric sandbox jars resolve from the network by default. Local
    // runs without Maven access forward gradle.properties overrides
    // (robolectric.offline + robolectric.dependency.dir) to the test JVM.
    tasks.withType<Test> {
        maxParallelForks = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        testLogging {
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
        systemProperty(
            "robolectric.offline",
            providers.gradleProperty("robolectric.offline").getOrElse("false"),
        )
        val robolectricDepDir = providers.gradleProperty("robolectric.dependency.dir")
        if (robolectricDepDir.isPresent) {
            systemProperty("robolectric.dependency.dir", robolectricDepDir.get())
        }
        val unitTestShard = providers.gradleProperty("unitTestShard").orNull?.trim().orEmpty()
        inputs.property("unitTestShard", unitTestShard)
        if (unitTestShard.isNotEmpty()) {
            val parts = unitTestShard.split("/")
            require(parts.size == 2 && parts.all { it.toIntOrNull() != null }) {
                "Invalid unitTestShard=$unitTestShard; expected i/n"
            }
            val shardIndex = parts[0].toInt()
            val shardTotal = parts[1].toInt()
            require(shardIndex in 1..shardTotal) {
                "unitTestShard=$unitTestShard out of range"
            }
            include { element ->
                if (element.isDirectory) {
                    true
                } else {
                    val outer = element.path.removeSuffix(".class").substringBefore('$')
                    Math.floorMod(outer.hashCode(), shardTotal) == shardIndex - 1
                }
            }
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    sourceSets {
        val sharedTestSources = "src/sharedTest/java"
        // sharedTest holds only Kotlin files. AGP 9 built-in Kotlin does not
        // compile Kotlin files from an extra java source directory.
        getByName("test").kotlin.directories += sharedTestSources
        getByName("androidTest").kotlin.directories += sharedTestSources
        getByName("androidTest").assets.directories += "$projectDir/schemas"
        getByName("test").resources.directories += "src/main/assets"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.01")

    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3:1.4.0-alpha15")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    // Foldable posture (FoldingFeature/HALF_OPENED) for tabletop timer layout.
    implementation("androidx.window:window:1.3.0")
    // Home-screen widget (Glance) renders the timer phase, task, and status.
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")

    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
    implementation("com.dylibso.chicory:runtime:1.7.5")
    implementation("computer.iroh:iroh-android:1.1.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")
    // Pinned Sentry SDK for crash reporting + Session Replay. No Sentry Gradle
    // plugin: the plugin injects a per-build UUID that would break the
    // byte-identical release gate, so mapping upload stays a manual follow-up.
    implementation("io.sentry:sentry-android:8.55.0")
    implementation("io.sentry:sentry-compose-android:8.55.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // R51-A04: permanent portrait glyph-measurement regression tests run on
    // the JVM through Robolectric native graphics, no emulator needed.
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.room:room-testing:2.7.2")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4-accessibility")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // R51-A04: releaseUnitTest runs Robolectric createComposeRule, which
    // launches ComponentActivity resolved from the release merged manifest.
    // debugImplementation covers debugUnitTest only; without this,
    // releaseUnitTest fails 12/12 with "Unable to resolve activity
    // ComponentActivity". Mirrors debug; same empty test activity.
    releaseImplementation("androidx.compose.ui:ui-test-manifest")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
    }
}

composeCompiler {
    // Kotlin 2.2 turned these two Compose compiler flags on by default. Keep
    // the Kotlin 2.1 code generation so the toolchain upgrade does not change
    // recomposition behavior; adopt them in a separate, tested change.
    featureFlags = setOf(
        ComposeFeatureFlag.OptimizeNonSkippingGroups.disabled(),
        ComposeFeatureFlag.PausableComposition.disabled(),
    )
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
