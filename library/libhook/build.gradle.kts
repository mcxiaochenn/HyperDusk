plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mcxiaochen.hyperdusk.libhook"
    compileSdk = 37
    compileSdkMinor = 0
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 37
        buildConfigField("String", "APP_MODULE_ID", "\"com.mcxiaochen.hyperdusk\"")
        consumerProguardFiles("consumer-rules.pro")
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++20"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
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
