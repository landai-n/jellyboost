plugins {
    alias(libs.plugins.jellyboost.android.feature)
}

android {
    namespace = "dev.jellyboost.feature.auth"
}

dependencies {
    implementation(projects.core.network)
    // Forgetting a saved server may take its downloads with it.
    implementation(projects.data.downloads)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.timber)
}
