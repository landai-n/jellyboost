package dev.jellyboost.core.ui.theme

import org.junit.jupiter.api.Test

/**
 * While a trailer shows on the wide stage, the top of the picture is clear and the lockup keeps its shade.
 * `ContrastRatioTest` measures the inks against [JellyfinGradients.STAGE_MEDIA_COPY_ALPHA]; this pins that the ramp
 * holds at least that from the lockup's top down.
 */
class StageMediaScrimTest {
    private fun alphaAt(
        stops: List<Pair<Float, Float>>,
        at: Float,
    ): Float {
        val after = stops.indexOfFirst { it.first >= at }
        if (after <= 0) return stops.first().second
        val (x0, a0) = stops[after - 1]
        val (x1, a1) = stops[after]
        return if (x1 == x0) a1 else a0 + (a1 - a0) * (at - x0) / (x1 - x0)
    }

    @Test
    fun `the top of the picture is clear down to the lead above the lockup`() {
        // A 440 dp stage whose facts column starts 94 dp above the foot.
        val copyTop = 1f - 94f / 440f
        val stops = JellyfinGradients.stageMediaScrimStops(copyTop)

        generateSequence(0f) { it + STEP }
            .takeWhile { it <= copyTop - JellyfinGradients.STAGE_MEDIA_LEAD }
            .forEach { check(alphaAt(stops, it) == 0f) { "shaded at $it" } }
        check(copyTop - JellyfinGradients.STAGE_MEDIA_LEAD >= CLEAR_SHARE) { "less than the top 55% is clear" }
    }

    @Test
    fun `from the lockup's top to the foot the shade never drops below the measured alpha`() {
        val copyTop = 1f - 94f / 440f
        val stops = JellyfinGradients.stageMediaScrimStops(copyTop)

        generateSequence(copyTop) { it + STEP }
            .takeWhile { it <= 1f }
            .forEach {
                check(alphaAt(stops, it) >= JellyfinGradients.STAGE_MEDIA_COPY_ALPHA - TOLERANCE) { "thin at $it" }
            }
        check(alphaAt(stops, 1f) == 1f) { "the foot must reach the page" }
    }

    @Test
    fun `a stage too short for the lead starts its ramp at the top`() {
        val stops = JellyfinGradients.stageMediaScrimStops(copyTop = 0.1f)

        check(alphaAt(stops, 0f) == 0f)
        check(alphaAt(stops, 0.1f) == JellyfinGradients.STAGE_MEDIA_COPY_ALPHA)
    }

    private companion object {
        const val STEP = 0.01f
        const val TOLERANCE = 0.0001f
        const val CLEAR_SHARE = 0.55f
    }
}
