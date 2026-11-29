plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mcxiaochen.hyperdusk.provision"
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        minSdk = 37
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
