package dev.jellyboost.player.tracks

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

internal class TrackMenuTest {
    private val video = MenuStream(index = 0, type = StreamType.OTHER, codec = "hevc")

    @Suppress("LongParameterList")
    private fun audio(
        index: Int,
        language: String,
        title: String? = null,
        isDefault: Boolean = false,
        channels: Int = 6,
        codec: String = "eac3",
    ) = MenuStream(
        index = index,
        type = StreamType.AUDIO,
        language = language,
        title = title,
        codec = codec,
        channels = channels,
        isDefault = isDefault,
    )

    @Suppress("LongParameterList")
    private fun sub(
        index: Int,
        language: String?,
        title: String? = null,
        codec: String = "subrip",
        isForced: Boolean = false,
        isDefault: Boolean = false,
        isExternal: Boolean = false,
        isHearingImpaired: Boolean = false,
    ) = MenuStream(
        index = index,
        type = StreamType.SUBTITLE,
        language = language,
        title = title,
        codec = codec,
        isForced = isForced,
        isDefault = isDefault,
        isExternal = isExternal,
        isHearingImpaired = isHearingImpaired,
    )

    private val english: (String) -> String = { code -> EN_NAMES[code] ?: code }
    private val french: (String) -> String = { code -> FR_NAMES[code] ?: code }

    private fun List<TrackEntry>.labels(
        nameOf: (String) -> String = english,
        offLabel: String = "Off",
    ) = map { it.label(nameOf, offLabel) }

    private val substance =
        listOf(
            video,
            audio(1, "eng", isDefault = true),
            sub(2, "eng", title = "English Forced", isForced = true),
            sub(3, "eng"),
            sub(4, "spa"),
        )

    private val mockingjay =
        listOf(
            video,
            audio(1, "eng", isDefault = true, channels = 8, codec = "truehd"),
            audio(2, "eng", channels = 6, codec = "ac3"),
            audio(3, "fre", title = "VFF"),
            sub(4, "fre", title = "FR Forced"),
            sub(5, "fre", title = "FR Full"),
            sub(6, "eng", title = "ENG Full"),
            sub(7, "eng", title = "ENG SDH"),
            sub(8, "eng", codec = "PGSSUB", isDefault = true),
        )

    private val dubbed =
        listOf(
            video,
            audio(1, "fre", title = "VFF", isDefault = true),
            audio(2, "fre", title = "VFQ"),
            audio(3, "eng", title = "VO"),
            audio(4, "eng", title = "Director's Commentary", channels = 2),
            sub(5, "fre", title = "Forcés", isForced = true),
            sub(6, "fre", codec = "ass"),
            sub(7, "fre"),
            sub(8, "eng", isExternal = true),
            sub(9, "eng", codec = "ass", isExternal = true),
        )

    private val reckoning =
        listOf(
            video,
            audio(1, "fra", title = "FR VFF : AC3 5.1", isDefault = true),
            audio(2, "fra", title = "FR VFQ : AC3 5.1"),
            audio(3, "eng", title = "ENG VO : AC3 5.1"),
            sub(4, "fra", title = "FR VFF Forced : SRT", isForced = true, isDefault = true),
            sub(5, "fra", title = "FR VFF Full : SRT"),
            sub(6, "fra", title = "FR VFQ Forced : SRT", isForced = true),
            sub(7, "fra", title = "FR VFQ Full : SRT"),
            sub(8, "eng", title = "ENG Full : SRT"),
        )

    @Nested
    inner class SubtitleEntries {
        @Test
        fun `The Substance - Off plays the English forced track, which is never listed`() {
            val entries = subtitleEntries(substance, audioInLanguage("eng"))
            entries.labels() shouldContainExactly listOf("Off", "English", "Spanish")
            entries[0].index shouldBe 2
            entries[0].off shouldBe true
            entries.entryFor(2)?.off shouldBe true
            entries.entryFor(NO_SUBTITLES)?.off shouldBe true
            entries.entryFor(null)?.off shouldBe true
            entries.entryFor(4)?.label(english, "Off") shouldBe "Spanish"
        }

        @Test
        fun `The Substance with Spanish audio - Off plays nothing`() {
            subtitleEntries(substance, audioInLanguage("spa"))[0].index shouldBe NO_SUBTITLES
        }

        @Test
        fun `Mockingjay - one French entry, English and English CC, text before PGS`() {
            val entries = subtitleEntries(mockingjay, audioInLanguage("eng"))
            entries.labels(french) shouldContainExactly listOf("Off", "Français", "Anglais", "Anglais [CC]")
            entries[0].index shouldBe NO_SUBTITLES
            entries[1].index shouldBe 5
            entries[2].index shouldBe 6
            entries[2].indexes shouldContainExactly listOf(6, 8)
            entries[3].index shouldBe 7
            entries[3].indexes shouldContainExactly listOf(7)
            entries.entryFor(4)?.off shouldBe true
        }

        @Test
        fun `Mockingjay with French audio - Off plays FR Forced`() {
            subtitleEntries(mockingjay, audioInLanguage("fr"))[0].index shouldBe 4
        }

        @Test
        fun `French-dubbed film - ASS before SRT, embedded before external`() {
            val entries = subtitleEntries(dubbed, audioInLanguage("fre"))
            entries.labels(french) shouldContainExactly listOf("Off", "Français", "Anglais")
            entries.map { it.index } shouldContainExactly listOf(5, 6, 9)
        }

        @Test
        fun `prefers the default-flagged text track, then embedded over external of the same format`() {
            val entries =
                subtitleEntries(
                    listOf(
                        sub(1, "eng", codec = "ass"),
                        sub(2, "eng", isDefault = true),
                        sub(3, "fre", isExternal = true),
                        sub(4, "fre"),
                    ),
                    audioInLanguage("eng"),
                )
            entries.map { it.index } shouldContainExactly listOf(NO_SUBTITLES, 2, 4)
        }

        @Test
        fun `a language with only SDH tracks has one plain entry`() {
            val entries = subtitleEntries(listOf(sub(1, "eng", isHearingImpaired = true)), audioInLanguage("fre"))
            entries.labels() shouldContainExactly listOf("Off", "English")
            entries[1].index shouldBe 1
        }

        @Test
        fun `hides tracks the server flagged forced by their line count`() {
            val entries =
                subtitleEntries(
                    listOf(
                        sub(1, "eng", codec = "ass", title = "Signs & Songs", isForced = true),
                        sub(2, "eng", codec = "ass"),
                    ),
                    audioInLanguage("eng"),
                )
            entries.map { it.index } shouldContainExactly listOf(1, 2)
            entries[1].indexes shouldContainExactly listOf(2)
        }

        @Test
        fun `the secondary menu - Off plays nothing`() {
            subtitleEntries(substance, audioInLanguage("eng"), plainOff = true)[0].index shouldBe NO_SUBTITLES
        }

        @Test
        fun `Off names the language of the forced track it plays`() {
            subtitleEntries(substance, audioInLanguage("eng"))[0].forcedLanguage shouldBe "en"
            subtitleEntries(substance, audioInLanguage("spa"))[0].forcedLanguage.shouldBeNull()
        }

        @Test
        fun `two untagged subtitles keep an entry each, named after their titles`() {
            val entries =
                subtitleEntries(listOf(sub(1, null, title = "Track A"), sub(2, "und", title = "Track B")), null)
            entries.labels() shouldContainExactly listOf("Off", "Track A", "Track B")
        }
    }

    @Nested
    inner class ForcedFor {
        @Test
        fun `finds the forced track of the audio language`() {
            forcedFor(mockingjay, audioInLanguage("fre"))?.index shouldBe 4
            forcedFor(mockingjay, audioInLanguage("eng")).shouldBeNull()
            forcedFor(dubbed, audioInLanguage("fr-CA"))?.index shouldBe 5
        }

        @Test
        fun `falls back to a single forced track with no language`() {
            forcedFor(listOf(sub(1, null, isForced = true)), audioInLanguage("eng"))?.index shouldBe 1
            forcedFor(
                listOf(sub(1, null, isForced = true), sub(2, "und", isForced = true)),
                audioInLanguage("eng"),
            ).shouldBeNull()
        }

        @Test
        fun `prefers text over image among forced tracks`() {
            val streams = listOf(sub(1, "eng", isForced = true, codec = "pgssub"), sub(2, "eng", isForced = true))
            forcedFor(streams, audioInLanguage("en"))?.index shouldBe 2
        }
    }

    @Nested
    inner class Variants {
        @Test
        fun `reads Quebec and France from titles and codes, as the server does`() {
            reckoning[2].variant() shouldBe Variant.QUEBEC
            reckoning[1].variant() shouldBe Variant.FRANCE
            MenuStream(index = 1, language = "fr-CA").variant() shouldBe Variant.QUEBEC
            audioInLanguage("fr-CA").variant() shouldBe Variant.QUEBEC
            MenuStream(index = 1, title = "TrueFrench").variant() shouldBe Variant.FRANCE
            reckoning[3].variant().shouldBeNull()
        }

        @Test
        fun `Mission Impossible - the forced track of the playing variant`() {
            forcedFor(reckoning, reckoning[1])?.index shouldBe 4
            forcedFor(reckoning, reckoning[2])?.index shouldBe 6
            forcedFor(reckoning, reckoning[3]).shouldBeNull()
            forcedFor(reckoning, audioInLanguage("fr"))?.index shouldBe 4
        }

        @Test
        fun `Mission Impossible - menus, and switching between dubs while subtitles are Off`() {
            audioEntries(reckoning).labels(french) shouldContainExactly
                listOf("Français", "Français canadien", "Anglais")
            val entries = subtitleEntries(reckoning, reckoning[2])
            entries.labels(french, offLabel = "Désactivés") shouldContainExactly
                listOf("Désactivés", "Français", "Anglais")
            entries[0].index shouldBe 6
            subtitleAfterAudioChange(reckoning, 4, reckoning[2]) shouldBe 6
            subtitleAfterAudioChange(reckoning, 6, reckoning[1]) shouldBe 4
            subtitleAfterAudioChange(reckoning, 6, reckoning[3]) shouldBe NO_SUBTITLES
            subtitleAfterAudioChange(reckoning, 8, reckoning[2]).shouldBeNull()
        }
    }

    @Nested
    inner class AudioEntries {
        @Test
        fun `Mockingjay - one English entry (default, then most channels), one French`() {
            val entries = audioEntries(mockingjay)
            entries.labels() shouldContainExactly listOf("English", "French")
            entries[0].index shouldBe 1
            entries[0].indexes shouldContainExactly listOf(1, 2)
        }

        @Test
        fun `French-dubbed film - VFF and VFQ apart, the commentary on its own, named from its title`() {
            val entries = audioEntries(dubbed)
            entries.labels(french) shouldContainExactly
                listOf("Français", "Français canadien", "Anglais", "Anglais – Director's Commentary")
            entries.map { it.index } shouldContainExactly listOf(1, 2, 3, 4)
            audioLanguage(dubbed[2]) shouldBe "fr-CA"
        }

        @Test
        fun `keeps audio description apart`() {
            val entries = audioEntries(listOf(audio(1, "eng"), audio(2, "eng", title = "Audio Description")))
            entries.labels() shouldContainExactly listOf("English", "English – Audio Description")
        }

        @Test
        fun `two untagged audio tracks keep an entry each`() {
            val entries = audioEntries(listOf(audio(1, "und", title = "Main"), audio(2, "und", title = "Alt")))
            entries.labels() shouldContainExactly listOf("Main", "Alt")
        }
    }

    @Nested
    inner class SubtitleAfterAudioChange {
        @Test
        fun `re-applies the forced track of the new audio while subtitles are Off`() {
            subtitleAfterAudioChange(mockingjay, NO_SUBTITLES, audioInLanguage("fre")) shouldBe 4
            subtitleAfterAudioChange(mockingjay, 4, audioInLanguage("eng")) shouldBe NO_SUBTITLES
            subtitleAfterAudioChange(dubbed, 5, audioInLanguage("eng")) shouldBe NO_SUBTITLES
            subtitleAfterAudioChange(dubbed, null, audioInLanguage("fr-CA")) shouldBe 5
        }

        @Test
        fun `leaves full subtitles and an already right forced track alone`() {
            subtitleAfterAudioChange(mockingjay, 6, audioInLanguage("fre")).shouldBeNull()
            subtitleAfterAudioChange(mockingjay, 4, audioInLanguage("fre")).shouldBeNull()
            subtitleAfterAudioChange(mockingjay, NO_SUBTITLES, audioInLanguage("eng")).shouldBeNull()
        }
    }

    private companion object {
        val EN_NAMES = mapOf("en" to "English", "fr" to "French", "es" to "Spanish", "fr-CA" to "Canadian French")
        val FR_NAMES = mapOf("en" to "Anglais", "fr" to "Français", "es" to "Espagnol", "fr-CA" to "Français canadien")
    }
}
