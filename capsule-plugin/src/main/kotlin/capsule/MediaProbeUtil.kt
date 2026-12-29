package capsule

import capsule.validation.FfprobeDurationProbe
import java.io.File

/**
 * Shared utility for probing media file durations via ffprobe.
 *
 * Extracted to eliminate duplication across CapsuleVideoTask, ManimEngineImpl,
 * and ManimVideoMixerImpl.
 *
 * VK-4 US-4a — the duration probe now delegates to the shared N1 contract
 * ([video.kernel.VideoDurationProbe]) via [FfprobeDurationProbe], which reuses
 * the kernel's pure [video.kernel.FfprobeDurationParser]. This makes capsule and
 * hyperframes parse ffprobe output identically instead of each carrying its own.
 */
public object MediaProbeUtil {
    /**
     * Probes the duration of a media file with ffprobe (default binary).
     */
    public fun probeDuration(file: File): Double = probeDuration(file, "ffprobe")

    /**
     * Probes the duration of a media file with the ffprobe binary at [ffprobePath].
     *
     * @return duration in seconds, or 0.0 when ffprobe is missing, fails, or
     *         prints something that is not a number.
     */
    public fun probeDuration(
        file: File,
        ffprobePath: String,
    ): Double = FfprobeDurationProbe(ffprobePath).probeSeconds(file)

    /**
     * Returns true if ffprobe is available in the system PATH.
     */
    public fun isFfprobeAvailable(): Boolean = isFfprobeAvailable("ffprobe")

    /**
     * Returns true if the ffprobe binary at [ffprobePath] is available and executable.
     */
    public fun isFfprobeAvailable(ffprobePath: String): Boolean = ProcessRunner.probe(ffprobePath, "-version")

    /**
     * Returns true when [file] carries at least one audio stream.
     *
     * Used by the audio post step (issue #4) to avoid invoking `loudnorm` on a
     * silent video: `[0:a]` is a hard FFmpeg requirement, so a loudness-only
     * pass on a video without audio can only fail. When ffprobe is missing or
     * fails, the answer is `true` (let the caller attempt and degrade) — the
     * probe must never turn a cosmetic optimisation into a hard failure.
     */
    public fun hasAudioStream(
        file: File,
        ffprobePath: String = "ffprobe",
    ): Boolean =
        runCatching {
            val result =
                ProcessRunner.run(
                    ffprobePath,
                    "-v",
                    "error",
                    "-select_streams",
                    "a",
                    "-show_entries",
                    "stream=codec_type",
                    "-of",
                    "csv=p=0",
                    file.absolutePath,
                )
            if (!result.isSuccess) return@runCatching true
            result.output.lineSequence().any { it.trim().startsWith("audio") }
        }.getOrDefault(true)
}
