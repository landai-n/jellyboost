package dev.jellyboost.core.common.distribution

/**
 * What the installed distribution may offer, bound once per product flavor in `:app`:
 * `oss` (no Google Play services, no Chromecast) and `play` (the Play Store build, with Chromecast).
 *
 * **Acquisition features ship in `oss` only, never in `play`** (owner decision, DECISIONS.md
 * 2026-12-14): the Discover tab and its home/search rows (M15 wave 5), the Request button on missing
 * seasons/episodes, and the Better version panel's Find it / Stop (M15 wave 4). The Play build may
 * keep the read-only part of Better version and the greyed missing rows, without the buttons.
 *
 * How a future acquisition feature plugs in, in order of preference:
 * 1. Its own module (e.g. `:feature:discover`), depended on by `:app` through `ossImplementation`
 *    only, so its code is absent from the Play APK. `:app:checkDistributionClasspaths` fails the
 *    build if a `play` runtime classpath reaches such a module; add each new one to its list.
 * 2. Where it must live in a shared module (a button on a screen both flavors draw), read
 *    [acquisition] and draw nothing, register nothing and call nothing when it is `false`.
 */
interface DistributionFeatures {
    /** `true` in `oss`, `false` in `play`. */
    val acquisition: Boolean
}
