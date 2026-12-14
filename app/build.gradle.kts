import java.io.File
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.internal.jvm.Jvm
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeFeatureFlag
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

@CacheableTask
abstract class CompileSharedCoreAotTask @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val wasmFile: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val compilerScript: RegularFileProperty

    @get:Classpath
    abstract val compilerClasspath: ConfigurableFileCollection

    @get:Input
    abstract val machineClassName: Property<String>

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    @TaskAction
    fun compile() {
        val classpathString = compilerClasspath.files
            .sortedBy { it.name }
            .joinToString(File.pathSeparator) { it.absolutePath }
        execOperations.exec {
            commandLine(
                Jvm.current().javaExecutable.absolutePath,
                "-cp",
                classpathString,
                compilerScript.get().asFile.absolutePath,
                wasmFile.get().asFile.absolutePath,
                outputJar.get().asFile.absolutePath,
                machineClassName.get(),
            )
        }
    }
}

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
        versionCode = 77
        versionName = "0.60.1"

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
        maxHeapSize = "1g"
        systemProperty(
            "pomodorough.chicory.cache.dir",
            layout.buildDirectory.dir("tmp/chicory-wasm-cache").get().asFile.absolutePath,
        )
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
            // Snake-draft the heaviest test classes across shards (starting from the highest
            // shard so shard 1 stays slightly lighter to offset its CI Gradle cache save) while
            // hashing every other class deterministically so the partition stays total and disjoint.
            val heavyClassRanks = listOf(
                "me/egigoka/pomodorough/data/R55AV18FoldProgressTest",
                "me/egigoka/pomodorough/data/R55AV18SignedOutCheckpointTest",
                "me/egigoka/pomodorough/data/R54A17AutomaticCompletionTest",
                "me/egigoka/pomodorough/data/R55AV18SignedOutQueueCostTest",
                "me/egigoka/pomodorough/data/R54A01RestoreRetryTest",
                "me/egigoka/pomodorough/data/R55A03CanonicalHeadNullBootstrapTest",
                "me/egigoka/pomodorough/data/LegacyDependencySyncGuardTest",
                "me/egigoka/pomodorough/data/LegacyDependencyReloadAdoptionTest",
                "me/egigoka/pomodorough/ui/ExpandedTimerPaneAccountTest",
                "me/egigoka/pomodorough/widget/WidgetRenderTest",
                "me/egigoka/pomodorough/data/R55AV18FoldControlTest",
                "me/egigoka/pomodorough/data/R54A09UninitializedLocalTest",
                "me/egigoka/pomodorough/ui/AdaptiveNavigationScreenTest",
                "me/egigoka/pomodorough/data/R55AV20AV23CancelledCommitTest",
                "me/egigoka/pomodorough/ui/R55AV09FoldControlsGapTest",
                "me/egigoka/pomodorough/ui/DurationStepperBoundsTest",
                "me/egigoka/pomodorough/data/LegacyDependencyAccountNetworkTest",
                "me/egigoka/pomodorough/data/LegacyDependencyAdoptionTest",
                "me/egigoka/pomodorough/ui/ConflictCardTextTest",
                "me/egigoka/pomodorough/data/iroh/R55AV26RoomCheckpointTest",
                "me/egigoka/pomodorough/data/LegacyDependencyRoomGateTest",
                "me/egigoka/pomodorough/ui/R55AV03FoldReadoutSizeTest",
                "me/egigoka/pomodorough/ui/R55AV01FoldPaneContrastTest",
                "me/egigoka/pomodorough/ui/R55AV07AV08TimerControlContrastTest",
            ).withIndex().associate { (index, path) -> path to index }
            include { element ->
                if (element.isDirectory) {
                    true
                } else {
                    val outer = element.path.removeSuffix(".class").substringBefore('$')
                    val assignedShard = heavyClassRanks[outer]?.let { rank ->
                        val pos = rank % shardTotal
                        if ((rank / shardTotal) % 2 == 0) shardTotal - 1 - pos else pos
                    } ?: Math.floorMod(outer.hashCode(), shardTotal)
                    assignedShard == shardIndex - 1
                }
            }
        }
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            // computer.iroh:iroh bundles desktop native libraries as Java resources.
            "win32-*/**",
            "darwin-*/**",
            "linux-*/**",
        )
    }

    sourceSets {
        val sharedTestSources = "src/sharedTest/java"
        // sharedTest holds only Kotlin files. AGP 9 built-in Kotlin does not
        // compile Kotlin files from an extra java source directory.
        getByName("test").kotlin.directories += sharedTestSources
        if (requestedTestBuildType == "release") {
            // Release smoke instrumentation is a single self-contained Java probe
            // (ReleaseIrohSmokeInstrumentation); excluding the debug Kotlin suite
            // avoids compiling and R8-shrinking 50+ UI/Room test files only to drop them.
            getByName("androidTest").kotlin.directories.clear()
            getByName("androidTest").resources.directories.clear()
        } else {
            getByName("androidTest").kotlin.directories += sharedTestSources
            getByName("androidTest").assets.directories += "$projectDir/schemas"
        }
        getByName("test").resources.directories += "src/main/assets"
    }
}

val isReleaseSmokeTestBuild = android.testBuildType == "release"

if (isReleaseSmokeTestBuild) {
    tasks.matching {
        it.name == "compileReleaseAndroidTestKotlin" || it.name == "kspReleaseAndroidTestKotlin"
    }.configureEach {
        if (this is org.gradle.api.tasks.SourceTask) {
            exclude("**/*.kt")
        } else {
            enabled = false
        }
    }
}

val compileSharedCoreAot = tasks.register<CompileSharedCoreAotTask>("compileSharedCoreAot") {
    wasmFile.set(layout.projectDirectory.file("src/main/assets/pomodorough_core.wasm"))
    compilerScript.set(rootProject.layout.projectDirectory.file("scripts/CompileSharedCoreAot.java"))
    compilerClasspath.from(
        configurations.named("debugUnitTestRuntimeClasspath").map { cfg ->
            cfg.incoming.artifactView {
                componentFilter { id ->
                    id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                        (id.group == "com.dylibso.chicory" || id.group == "org.ow2.asm")
                }
                attributes {
                    attribute(
                        org.gradle.api.artifacts.type.ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE,
                        "jar",
                    )
                }
            }.files
        },
    )
    machineClassName.set("me.egigoka.pomodorough.core.aot.PomodoroughCoreMachine")
    outputJar.set(layout.buildDirectory.file("generated/chicory-aot/pomodorough-core-aot.jar"))
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.01")

    implementation(composeBom)
    if (!isReleaseSmokeTestBuild) {
        androidTestImplementation(composeBom)
    }
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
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

    testImplementation("com.dylibso.chicory:compiler:1.7.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // R51-A04: permanent portrait glyph-measurement regression tests run on
    // the JVM through Robolectric native graphics, no emulator needed.
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    if (!isReleaseSmokeTestBuild) {
        androidTestImplementation(files(compileSharedCoreAot.flatMap { it.outputJar }))
        androidTestImplementation("androidx.test.ext:junit:1.2.1")
        androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
        androidTestImplementation("androidx.room:room-testing:2.7.2")
        androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
        androidTestImplementation("androidx.compose.ui:ui-test-junit4")
        androidTestImplementation("androidx.compose.ui:ui-test-junit4-accessibility")
    }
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
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_stability.conf"))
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
