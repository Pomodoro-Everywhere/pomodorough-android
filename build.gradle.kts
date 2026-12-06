plugins {
    id("com.android.application") version "9.5.2" apply false
    // AGP 9 compiles Kotlin itself (built-in Kotlin), so app/ no longer applies
    // this plugin. Declaring it here keeps Kotlin Gradle plugin 2.4.21 on the
    // build classpath; without it AGP falls back to its own KGP 2.2.10.
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21" apply false
    id("com.google.devtools.ksp") version "2.3.14" apply false
}

allprojects {
    dependencyLocking {
        lockAllConfigurations()
    }
}
