plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.dev.nagi"
    compileSdk = 37

    val baseVersion = "1.0.2"

    fun gitOutput(vararg args: String): String = runCatching {
        val execOut = providers.exec {
            commandLine("git", *args)
            isIgnoreExitValue = true
        }
        if (execOut.result.get().exitValue == 0) execOut.standardOutput.asText.get().trim() else ""
    }.getOrDefault("")

    val envVersionName = System.getenv("APP_VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() }
    val envVersionCode = System.getenv("APP_VERSION_CODE")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
    val computedVersionCode = envVersionCode
        ?: (gitOutput("rev-list", "--count", "HEAD").toIntOrNull()?.takeIf { it >= 3 } ?: 3)
    val computedVersionName = envVersionName ?: run {
        val stableTagRe = Regex("^v\\d+\\.\\d+\\.\\d+$")
        val latestStableTag = gitOutput("tag", "-l", "v[0-9]*.[0-9]*.[0-9]*", "--merged", "HEAD")
            .lineSequence()
            .map { it.trim() }
            .filter { stableTagRe.matches(it) }
            .sortedWith(
                compareBy<String>(
                    { it.removePrefix("v").split(".")[0].toInt() },
                    { it.removePrefix("v").split(".")[1].toInt() },
                    { it.removePrefix("v").split(".")[2].toInt() },
                ),
            )
            .lastOrNull()
        val ciCount = if (latestStableTag != null) {
            gitOutput("rev-list", "--count", "$latestStableTag..HEAD").toIntOrNull() ?: 0
        } else {
            gitOutput("rev-list", "--count", "HEAD").toIntOrNull() ?: 0
        }
        val shortSha = gitOutput("rev-parse", "--short=7", "HEAD").ifBlank { "local" }
        if (ciCount == 0) baseVersion else "$baseVersion-ci.$ciCount.$shortSha"
    }

    defaultConfig {
        applicationId = "com.dev.nagi"
        minSdk = 26
        targetSdk = 35
        versionCode = computedVersionCode
        versionName = computedVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        localeFilters += listOf("en")
    }

    val ksFile = System.getenv("NAGI_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    val ksPass = System.getenv("NAGI_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
    val keyAliasEnv = System.getenv("NAGI_KEY_ALIAS")?.takeIf { it.isNotBlank() }
    val keyPassEnv = System.getenv("NAGI_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
    val anySigningEnv = listOf(ksFile, ksPass, keyAliasEnv, keyPassEnv).any { it != null }
    val allSigningEnv = listOf(ksFile, ksPass, keyAliasEnv, keyPassEnv).all { it != null }
    if (anySigningEnv && !allSigningEnv) {
        error("Incomplete NAGI_* signing environment variables; set all four or none.")
    }

    signingConfigs {
        if (allSigningEnv) {
            create("release") {
                storeFile = file(ksFile!!)
                storePassword = ksPass
                keyAlias = keyAliasEnv
                keyPassword = keyPassEnv
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (allSigningEnv) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = true
        disable += setOf(
            "GradleDependency",
            "AndroidGradlePluginVersion",
            "NewerVersionAvailable",
            "OldTargetApi",
            "QueryAllPackagesPermission",
        )
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.activity:activity-compose:1.13.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
}
