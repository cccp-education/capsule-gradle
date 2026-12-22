package capsule.adapter.revealjs

import contracts.i18n.LanguageCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class DeckHandoffContractTest {
    private val sourceDeck =
        """
        = Demo Deck

        == Intro
        [NOTE.speaker]
        --
        Welcome to the capsule.
        --

        == Closing
        [NOTE.speaker]
        --
        Goodbye.
        --
        """.trimIndent()

    private fun variant(
        language: String,
        notes: String? = null,
    ): String =
        buildString {
            appendLine("= Demo Deck")
            if (LanguageCatalog.findByCode(language)?.rtl == true) appendLine(":revealjs_direction: rtl")
            appendLine()
            appendLine("== Intro")
            appendLine("[NOTE.speaker]")
            appendLine("--")
            appendLine(notes ?: "Welcome to the capsule ($language).")
            appendLine("--")
            appendLine()
            appendLine("== Closing")
            appendLine("[NOTE.speaker]")
            appendLine("--")
            appendLine(notes ?: "Goodbye ($language).")
            appendLine("--")
        }

    @Test
    fun `all 22 catalog language variants satisfy the deck to capsule handoff`() {
        LanguageCatalog.supportedCodes().forEach { language ->
            val report = DeckHandoffContract.verify(sourceDeck, variant(language), language)

            assertThat(report.passed)
                .describedAs("handoff must pass for $language: ${report.summary()}")
                .isTrue()
            assertThat(report.variantSegments).isEqualTo(2)
            assertThat(report.sourceSegments).isEqualTo(2)
            assertThat(report.sourceDigest).hasSize(64)
        }
    }

    @Test
    fun `missing speaker notes are reported`() {
        val noNotes = "= Demo Deck\n\n== Intro\nbody\n\n== Closing\nbody\n"
        val report = DeckHandoffContract.verify(sourceDeck, noNotes, "en")
        assertThat(report.findings.map { it.code }).contains(DeckHandoffFindingCode.NOTES_MISSING)
    }

    @Test
    fun `segment count drift is reported`() {
        val drifted = "= Demo Deck\n\n== Intro\n[NOTE.speaker]\n--\nonly one\n--\n"
        val report = DeckHandoffContract.verify(sourceDeck, drifted, "en")
        assertThat(report.findings.map { it.code }).contains(DeckHandoffFindingCode.SEGMENT_COUNT_DRIFT)
    }

    @Test
    fun `rtl direction is required for rtl languages and forbidden for ltr`() {
        val missingRtl = variant("ar").replace(":revealjs_direction: rtl\n", "")
        assertThat(DeckHandoffContract.verify(sourceDeck, missingRtl, "ar").findings.map { it.code })
            .contains(DeckHandoffFindingCode.RTL_DIRECTION_MISSING)

        val unexpectedRtl = variant("en").replace("= Demo Deck\n", "= Demo Deck\n:revealjs_direction: rtl\n")
        assertThat(DeckHandoffContract.verify(sourceDeck, unexpectedRtl, "en").findings.map { it.code })
            .contains(DeckHandoffFindingCode.RTL_DIRECTION_UNEXPECTED)
    }

    @Test
    fun `unknown language and empty variant are reported`() {
        val unknown = DeckHandoffContract.verify(sourceDeck, variant("en"), "xx")
        assertThat(unknown.findings.map { it.code }).contains(DeckHandoffFindingCode.UNKNOWN_LANGUAGE)

        val empty = DeckHandoffContract.verify(sourceDeck, "   ", "en")
        assertThat(empty.findings.map { it.code }).contains(DeckHandoffFindingCode.EMPTY_VARIANT)
    }
}
