package capsule.adapter.revealjs

import contracts.i18n.LanguageCatalog
import java.security.MessageDigest

public enum class DeckHandoffFindingCode {
    UNKNOWN_LANGUAGE,
    EMPTY_SOURCE,
    EMPTY_VARIANT,
    NOTES_MISSING,
    SEGMENT_COUNT_DRIFT,
    RTL_DIRECTION_MISSING,
    RTL_DIRECTION_UNEXPECTED,
    SOURCE_MUTATED,
}

public data class DeckHandoffFinding(
    val code: DeckHandoffFindingCode,
    val message: String,
)

public data class DeckHandoffReport(
    val language: String,
    val sourceSegments: Int,
    val variantSegments: Int,
    val sourceDigest: String,
    val findings: List<DeckHandoffFinding>,
) {
    val passed: Boolean get() = findings.isEmpty()

    public fun summary(): String =
        if (passed) {
            "OK $language — $variantSegments segment(s)"
        } else {
            findings.joinToString("\n") { "$language: ${it.code} — ${it.message}" }
        }
}

/**
 * Contract for the deck → capsule handoff (GBL-035 / `CAP-SLD-1`).
 *
 * Validates that a translated deck variant can be consumed by capsule without
 * modifying the source deck: speaker notes are preserved (same segments),
 * RTL direction matches the N0 language catalog, and the source text is
 * byte-identical before and after parsing.
 */
public object DeckHandoffContract {
    private const val RTL_ATTRIBUTE = ":revealjs_direction: rtl"

    public fun verify(
        sourceAdoc: String,
        variantAdoc: String,
        language: String,
        deckName: String = "deck",
    ): DeckHandoffReport {
        val sourceDigest = sha256(sourceAdoc)
        val findings = mutableListOf<DeckHandoffFinding>()

        val known = LanguageCatalog.findByCode(language)
        if (known == null) {
            findings += DeckHandoffFinding(DeckHandoffFindingCode.UNKNOWN_LANGUAGE, "language '$language' is not in LanguageCatalog")
        }
        if (sourceAdoc.isBlank()) {
            findings += DeckHandoffFinding(DeckHandoffFindingCode.EMPTY_SOURCE, "source deck is empty")
        }
        if (variantAdoc.isBlank()) {
            findings += DeckHandoffFinding(DeckHandoffFindingCode.EMPTY_VARIANT, "variant deck is empty")
        }

        val sourceSegments =
            if (sourceAdoc.isBlank()) {
                emptyList()
            } else {
                RevealJsSpeakerNoteParser.parse(sourceAdoc, "${deckName}_source").segments
            }
        val variantSegments =
            if (variantAdoc.isBlank()) {
                emptyList()
            } else {
                RevealJsSpeakerNoteParser.parse(variantAdoc, "${deckName}_$language").segments
            }

        if (sourceSegments.isNotEmpty() && variantSegments.isEmpty()) {
            findings +=
                DeckHandoffFinding(
                    DeckHandoffFindingCode.NOTES_MISSING,
                    "source has ${sourceSegments.size} speaker-note segment(s), variant has none",
                )
        }
        if (sourceSegments.isNotEmpty() && variantSegments.isNotEmpty() && sourceSegments.size != variantSegments.size) {
            findings +=
                DeckHandoffFinding(
                    DeckHandoffFindingCode.SEGMENT_COUNT_DRIFT,
                    "variant has ${variantSegments.size} segment(s), source has ${sourceSegments.size}",
                )
        }

        val expectedRtl = known?.rtl == true
        val hasRtl = variantAdoc.lines().any { it.trim() == RTL_ATTRIBUTE }
        if (expectedRtl && !hasRtl) {
            findings +=
                DeckHandoffFinding(
                    DeckHandoffFindingCode.RTL_DIRECTION_MISSING,
                    "RTL language '$language' requires '$RTL_ATTRIBUTE'",
                )
        }
        if (known != null && !expectedRtl && hasRtl) {
            findings +=
                DeckHandoffFinding(
                    DeckHandoffFindingCode.RTL_DIRECTION_UNEXPECTED,
                    "LTR language '$language' must not carry '$RTL_ATTRIBUTE'",
                )
        }

        if (sha256(sourceAdoc) != sourceDigest) {
            findings += DeckHandoffFinding(DeckHandoffFindingCode.SOURCE_MUTATED, "source deck changed during handoff parsing")
        }

        return DeckHandoffReport(
            language = language,
            sourceSegments = sourceSegments.size,
            variantSegments = variantSegments.size,
            sourceDigest = sourceDigest,
            findings = findings,
        )
    }

    private fun sha256(value: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
