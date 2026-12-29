package capsule.audio

/**
 * Configuration section for audio post-production (CAP-AUDIO US-1).
 *
 * Applies BGM mix, loudness normalization (EBU R128), and sidechain
 * ducking to the final capsule WebM, *after* subtitle burn-in and
 * *before* MP4 format conversion. This is a pure config data class —
 * the `AudioPostProcessor` (US-2) consumes it.
 *
 * BGM, ducking and the two-pass chain default to disabled/empty to preserve
 * backward compatibility. **Loudness normalization is the exception**: it is
 * on by default (issue #4) and can be opted out with
 * [loudnessNormalizationEnabled]. A video without an audio stream skips the
 * step regardless (see [capsule.CapsuleVideoTask.applyAudioPostIfEnabled]).
 *
 * @param bgmEnabled      `true` to mix background music under the voice
 *        track (default `false` — opt-in).
 * @param bgmFile         absolute or relative path to the BGM audio
 *        file (default `""` — no BGM file). When [bgmEnabled] is true
 *        but this is blank, the post-processor degrades gracefully
 *        (keeps the original video, logs a warning).
 * @param bgmLevel        BGM level in dB (default `-18.0` — typical
 *        music bed level under a voice track).
 * @param loudnessTarget  target loudness in LUFS for EBU R128
 *        normalization (default `-16.0` — standard for streaming web
 *        content). Set `-14.0` for YouTube, whose normalisation reference
 *        is −14 LUFS; the value is measured on the final produced file
 *        (after BGM mix, ducking and mux), never on an intermediate.
 * @param loudnessNormalizationEnabled `true` to apply EBU R128 loudness
 *        normalization (default `true` — issue #4). Set `false` to keep the
 *        captured narration untouched (e.g. a downstream chain that normalises
 *        itself). Disabling it while BGM/ducking/two-pass are also off makes
 *        the whole step a no-op.
 * @param duckingEnabled  `true` to enable sidechain compression that
 *        lowers the BGM when the voice speaks (default `false` —
 *        opt-in, requires [bgmEnabled] to have an effect).
 * @param twoPassLoudnessEnabled `true` to normalise loudness in two passes
 *        (default `false` — single-input only).
 * @param bgmLibraryFile  path to a `music-library.json` manifest (default `""`).
 *        When set and [bgmFile] is blank, the BGM is resolved from the library
 *        (HF-MUSIC-LIBRARY US-6).
 * @param bgmTrack        library track id to resolve (default `""`).
 * @param bgmMood         library mood to resolve when no track id is set
 *        (default `""`).
 */
public data class AudioPostConfig(
    val bgmEnabled: Boolean = false,
    val bgmFile: String = "",
    val bgmLevel: Double = -18.0,
    val loudnessTarget: Double = -16.0,
    val loudnessNormalizationEnabled: Boolean = true,
    val duckingEnabled: Boolean = false,
    val twoPassLoudnessEnabled: Boolean = false,
    val bgmLibraryFile: String = "",
    val bgmTrack: String = "",
    val bgmMood: String = "",
)
