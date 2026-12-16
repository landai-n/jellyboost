plugins {
    alias(libs.plugins.jellyboost.android.library.compose)
    alias(libs.plugins.jellyboost.android.hilt)
    // `oss` / `play` / `full`: every Google Cast type lives in `src/play/` (which `full` also compiles),
    // `src/oss/` holds the no-op seam.
    alias(libs.plugins.jellyboost.android.distribution)
}

android {
    namespace = "dev.jellyboost.player"
}

dependencies {
    api(projects.core.common)
    implementation(projects.core.ui)
    implementation(projects.core.network)
    // The segment-skip and picture-in-picture preferences live in the datastore module.
    implementation(projects.core.datastore)
    implementation(projects.data)
    implementation(projects.data.downloads)

    // `implementation`, not `api`: no public declaration in this module names a Media3 type —
    // `PlayerViewModel.videoPlayer` (a `StateFlow<Player?>`) is `internal` — so `:app` compiles
    // against none of them.
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.ui.compose)
    implementation(libs.jellyfin.media3.ffmpeg.decoder)

    // Styled ASS/SSA (M14 track 6), behind a default-off preference. `media3-effect` is pinned
    // alongside it so the whole Media3 graph stays on one version.
    implementation(libs.libass.media)
    implementation(libs.libass.kt)
    implementation(libs.androidx.media3.effect)

    // Chromecast, `play` and `full` only: the `oss` runtime classpath must hold no
    // `com.google.android.gms` artifact (`:app:checkDistributionClasspaths`). `media3-cast` brings the
    // last three transitively; they are declared because `src/play/` names their types directly
    // (CastContext/CastOptions, MediaRouteButton, and the AppCompat theme of the cast button).
    listOf("play", "full").forEach { flavor ->
        "${flavor}Implementation"(libs.androidx.media3.cast)
        "${flavor}Implementation"(libs.play.services.cast.framework)
        "${flavor}Implementation"(libs.androidx.mediarouter)
        "${flavor}Implementation"(libs.androidx.appcompat)
    }

    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.okhttp)
    implementation(libs.timber)

    // `TrickplayPreview` builds its own `ImageRequest` (a token-stripped cache key), so it names
    // `coil3` types directly. Declared here since `:core:ui` does not export Coil as `api`.
    implementation(libs.coil.compose)

    // The SDK's inline request helpers (`ApiClient.delete`, used by `SdkPlayerApi`) build a kotlin-logging
    // logger in this module's own bytecode; local unit tests lose slf4j-api with the excluded Android binding
    // (root build file), so the no-op provider puts it back, as in `:core:network`.
    testRuntimeOnly(libs.slf4j.nop)
}
