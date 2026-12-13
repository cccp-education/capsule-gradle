package capsule.multilang

import contracts.i18n.LanguageCatalog
import video.kernel.voice.VoiceSelector
import video.kernel.voice.VoiceTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * HF-VOICE-PROVIDER A-3 — [VoiceMapping.voiceCatalog] exposes the per-language
 * Piper/espeak mapping as the neutral N1 `VoiceCatalog`.
 */
class VoiceMappingTest {
    @Test
    fun `the catalog has one neural and one formant voice per language`() {
        val catalog = VoiceMapping.voiceCatalog()

        assertEquals(LanguageCatalog.ALL.size * 2, catalog.voices.size)

        LanguageCatalog.ALL.forEach { language ->
            val code = language.code
            val piper = catalog.find("piper-$code")
            val espeak = catalog.find("espeak-$code")
            assertNotNull(piper, "missing piper voice for $code")
            assertNotNull(espeak, "missing espeak voice for $code")
            assertEquals(VoiceTier.NEURAL, piper.tier)
            assertEquals(VoiceTier.FORMANT, espeak.tier)
        }
    }

    @Test
    fun `a language selection prefers the neural voice over formant`() {
        val catalog = VoiceMapping.voiceCatalog()

        val selection = VoiceSelector.select(catalog, languageCode = "fr")

        val selected = selection as video.kernel.voice.VoiceSelection.Selected
        assertEquals("piper-fr", selected.voice.id)
    }

    @Test
    fun `every declared piper voice is local and neural`() {
        val catalog = VoiceMapping.voiceCatalog()

        catalog.byTier(VoiceTier.NEURAL).forEach { voice ->
            assertTrue(voice.provider == "piper", "neural voice ${voice.id} must be piper")
            assertTrue(!voice.cloud, "piper voice ${voice.id} must be local")
        }
    }
}
