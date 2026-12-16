plugins {
    alias(libs.plugins.jellyboost.android.feature)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.jellyboost.feature.discover"
}

// An acquisition module (DECISIONS 2026-12-14, 2026-12-16): `:app` depends on it through `ossImplementation` and
// `fullImplementation` only; `:app:checkDistributionClasspaths` fails a `play` runtime classpath that reaches it.
dependencies {
    implementation(libs.androidx.paging.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)
    testImplementation(libs.androidx.paging.testing)
}
