plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    // Keep Kotlin available for modules that rely on AGP's built-in Kotlin support.
    alias(libs.plugins.kotlin.android) apply false
}
