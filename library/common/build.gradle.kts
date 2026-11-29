plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mcxiaochen.hyperdusk.common"
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        minSdk = 37
        consumerProguardFiles("src/main/keepRules/rules.keep")
        buildConfigField("String", "APP_MODULE_ID", "\"com.mcxiaochen.hyperdusk\"")
        buildConfigField("boolean", "STATUS_BAR_FOLLOW_AVAILABLE", "true")
        buildConfigField("boolean", "STATUS_BAR_FOLLOW_SERVER_AVAILABLE", "true")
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

dependencies {
    api(libs.bundles.miuix)
    // libxposed API 102: provided by the framework on device.
    compileOnlyApi(libs.libxposed.api)
    api(libs.libxposed.service)
}
