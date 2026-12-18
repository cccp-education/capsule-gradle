package capsule

import capsule.audio.AudioPostConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TDD unit tests for [AudioPostConfig] — CAP-AUDIO US-1.
 *
 * BGM, ducking and the two-pass chain keep backward-compat disabled defaults.
 * Loudness normalization is **on by default** (issue #4) and can be opted out
 * with [AudioPostConfig.loudnessNormalizationEnabled].
 */
class AudioPostConfigTest {
    @Test
    fun `AudioPostConfig defaults keep BGM off and loudness on`() {
        val config = AudioPostConfig()
        assertFalse(config.bgmEnabled, "bgmEnabled should default to false (no BGM by default)")
        assertEquals("", config.bgmFile, "bgmFile should default to empty string")
        assertEquals(-18.0, config.bgmLevel, 0.001, "bgmLevel should default to -18.0 dB")
        assertEquals(-16.0, config.loudnessTarget, 0.001, "loudnessTarget should default to -16.0 LUFS EBU R128")
        assertTrue(config.loudnessNormalizationEnabled, "loudnessNormalizationEnabled should default to true (issue #4)")
        assertFalse(config.duckingEnabled, "duckingEnabled should default to false")
        assertFalse(config.twoPassLoudnessEnabled, "twoPassLoudnessEnabled should default to false (single-pass backward compat)")
    }

    @Test
    fun `AudioPostConfig can opt out of loudness normalization`() {
        val config = AudioPostConfig(loudnessNormalizationEnabled = false)
        assertFalse(config.loudnessNormalizationEnabled)
        assertEquals(-16.0, config.loudnessTarget, 0.001, "the target is kept even when normalization is off")
    }

    @Test
    fun `AudioPostConfig can enable BGM with explicit values`() {
        val config =
            AudioPostConfig(
                bgmEnabled = true,
                bgmFile = "/music/loop.mp3",
                bgmLevel = -20.0,
                loudnessTarget = -14.0,
                duckingEnabled = true,
            )
        assertTrue(config.bgmEnabled)
        assertEquals("/music/loop.mp3", config.bgmFile)
        assertEquals(-20.0, config.bgmLevel, 0.001)
        assertEquals(-14.0, config.loudnessTarget, 0.001)
        assertTrue(config.duckingEnabled)
    }

    @Test
    fun `AudioPostConfig is a data class with equals by value`() {
        val a = AudioPostConfig(bgmEnabled = true, bgmFile = "x.mp3", bgmLevel = -20.0, loudnessTarget = -14.0, duckingEnabled = true)
        val b = AudioPostConfig(bgmEnabled = true, bgmFile = "x.mp3", bgmLevel = -20.0, loudnessTarget = -14.0, duckingEnabled = true)
        assertEquals(a, b, "data class equals should be by value")
    }

    @Test
    fun `AudioPostConfig copy preserves unmodified fields`() {
        val base = AudioPostConfig(bgmEnabled = true, bgmFile = "x.mp3", bgmLevel = -20.0, loudnessTarget = -14.0, duckingEnabled = true)
        val copy = base.copy(duckingEnabled = false)
        assertTrue(copy.bgmEnabled)
        assertEquals("x.mp3", copy.bgmFile)
        assertEquals(-20.0, copy.bgmLevel, 0.001)
        assertEquals(-14.0, copy.loudnessTarget, 0.001)
        assertFalse(copy.duckingEnabled)
    }
}
