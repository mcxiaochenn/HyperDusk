plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mcxiaochen.hyperdusk.core"
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        minSdk = 37
        consumerProguardFiles("src/main/keepRules/rules.keep")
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

dependencies {
    api(projects.library.common)
    api(libs.appiconloader)
}
