plugins {
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidLibrary) apply false
    alias(libs.plugins.composeHotReload) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.androidKotlinMultiplatformLibrary) apply false
    alias(libs.plugins.androidLint) apply false
}

// The version is defined in KSyn.kt so that it only has to be updated in one place.
// It is used by ksyn/build.gradle.kts and ksyn-compose/build.gradle.kts.
val ksynSourcePath = "ksyn/src/commonMain/kotlin/com/softsynth/ksyn/KSyn.kt"
val ksynSource = providers.fileContents(layout.projectDirectory.file(ksynSourcePath)).asText.get()

fun findVersionNumber(name: String): String =
    Regex("""^\s*(?:\w+\s+)?const\s+val\s+$name\b[^=\n]*=\s*(\d+)""", RegexOption.MULTILINE)
        .find(ksynSource)?.groupValues?.get(1)
        ?: throw GradleException("Could not find \"const val $name = <number>\" in $ksynSourcePath")

version = listOf("VERSION_MAJOR", "VERSION_MINOR", "VERSION_REVISION")
    .joinToString(".") { findVersionNumber(it) }
