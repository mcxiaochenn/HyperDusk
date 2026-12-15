import com.android.build.api.dsl.ApplicationBuildType
import com.android.build.gradle.tasks.PackageAndroidArtifact
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties
import java.util.TimeZone

plugins {
    alias(libs.plugins.android.application)
}

val apkId = "HyperDusk"
val gitHash: String by lazy { runGitCommand("rev-parse", "--short", "HEAD") ?: "unknown" }
val gitCommitCount: Int by lazy {
    runGitCommand("rev-list", "--count", "HEAD")?.toIntOrNull()?.coerceAtLeast(1) ?: 2
}
val defaultVersionName = "0.2.0"
val resolvedVersionName: String by lazy {
    (findProperty("appVersionName") as? String)?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable("HYPERDUSK_VERSION_NAME").orNull?.takeIf { it.isNotBlank() }
        ?: defaultVersionName
}
val updateChannel: String by lazy {
    val raw = (findProperty("updateChannel") as? String)
        ?: providers.environmentVariable("HYPERDUSK_UPDATE_CHANNEL").orNull
        ?: "ci"
    when (raw.lowercase()) {
        "stable" -> "stable"
        "beta" -> "beta"
        else -> "ci"
    }
}

fun runGitCommand(vararg args: String): String? = runCatching {
    ProcessBuilder(listOf("git") + args)
        .redirectErrorStream(true)
        .start()
        .let { process ->
            val output = process.inputStream.bufferedReader().readText().trim()
            if (process.waitFor() == 0 && output.isNotBlank()) output else null
        }
}.getOrNull()

fun loadPropertiesFromFile(fileName: String): Properties? =
    rootProject.file(fileName).takeIf { it.isFile }?.let { file ->
        Properties().apply { file.inputStream().use { load(it) } }
    }

android {
    namespace = "com.mcxiaochen.hyperdusk"
    compileSdk = 37
    compileSdkMinor = 0
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = namespace
        minSdk = 37
        targetSdk = 37
        versionCode = gitCommitCount
        versionName = resolvedVersionName

        val buildTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss").apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.format(Date())

        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
        buildConfigField("String", "GIT_HASH", "\"$gitHash\"")
        buildConfigField("String", "UPDATE_CHANNEL", "\"$updateChannel\"")
        buildConfigField("String", "GITHUB_REPO", "\"mcxiaochenn/HyperDusk\"")
        buildConfigField("String", "CN_UPDATE_BASE_URL", "\"https://hyperdusk.mcxiaochen.top\"")
        buildConfigField("String", "GLOBAL_PAGES_RAW_BASE_URL", "\"https://raw.githubusercontent.com/mcxiaochenn/HyperDusk/pages\"")
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        resources {
            merges += listOf("META-INF/xposed/*")
        }
        dex {
            useLegacyPackaging = true
        }
    }

    val signingProperties = loadPropertiesFromFile("signing.properties")
    fun signingValue(propertyName: String, environmentName: String): String? =
        signingProperties?.getProperty(propertyName)?.takeIf { it.isNotBlank() }
            ?: providers.environmentVariable(environmentName).orNull?.takeIf { it.isNotBlank() }

    val releaseStorePath = signingValue("storeFile", "RELEASE_KEYSTORE_FILE")
    val releaseStorePassword = signingValue("storePassword", "RELEASE_KEYSTORE_PASSWORD")
    val releaseKeyAlias = signingValue("keyAlias", "RELEASE_KEY_ALIAS")
    val releaseKeyPassword = signingValue("keyPassword", "RELEASE_KEY_PASSWORD")

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (releaseStorePath != null && releaseStorePassword != null && releaseKeyAlias != null && releaseKeyPassword != null) {
            create("custom") {
                storeFile = file(releaseStorePath)
                this.storePassword = releaseStorePassword
                this.keyAlias = releaseKeyAlias
                this.keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    val signing = if (signingConfigs.findByName("custom") != null) {
        signingConfigs.getByName("custom")
    } else {
        signingConfigs.getByName("debug")
    }

    buildTypes {
        debug {
            // debug 必须固定用仓库内的 debug.keystore，避免 CI 有 release 凭据时把 debug 也签成 release
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            signingConfig = signingConfigs.findByName("custom") ?: signingConfigs.getByName("debug")
            optimization.enable = true
        }
    }

    lint {
        toolchain {
            languageVersion = JavaLanguageVersion.of(25)
        }
    }
}

afterEvaluate {
    base {
        // AGP 会自动追加 buildType 后缀，这里只保留「HyperDusk-<version>」
        archivesName.set("$apkId-${android.defaultConfig.versionName}")
    }
}

tasks.withType<PackageAndroidArtifact> {
    doFirst { appMetadata.asFile.orNull?.writeText("") }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

kotlin.jvmToolchain(25)

dependencies {
    implementation(libs.viewpager2)
    implementation(libs.constraintlayout) {
        // fan.miuix:appcompat 已内置 androidx.appcompat 类，必须排除官方 appcompat
        exclude(group = "androidx.appcompat", module = "appcompat")
    }
    implementation(libs.coordinatorlayout)
    implementation(projects.library.core)
    implementation(projects.library.common)
    // Hook implementation is packaged into the APK; the app process never loads it.
    implementation(projects.library.libhook)
    implementation(projects.library.provision)

    api(libs.room.runtime)
    api(libs.room.ktx)
    annotationProcessor(libs.room.compiler)
}
