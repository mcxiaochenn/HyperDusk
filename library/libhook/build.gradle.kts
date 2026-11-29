plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mcxiaochen.hyperdusk.libhook"
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        minSdk = 37
        buildConfigField("String", "APP_MODULE_ID", "\"com.mcxiaochen.hyperdusk\"")
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        toolchain {
            languageVersion = JavaLanguageVersion.of(25)
        }
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    api(projects.library.common)
    // libxposed API 102: provided by the framework inside injected processes.
    compileOnly(libs.libxposed.api)
}
