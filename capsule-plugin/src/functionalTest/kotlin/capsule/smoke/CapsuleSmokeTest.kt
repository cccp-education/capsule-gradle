package capsule.smoke

import capsule.MediaProbeUtil
import capsule.Mp4ConversionCommand
import capsule.ProcessRunner
import capsule.ScreenshotPlanner
import capsule.SubtitleEntry
import capsule.VttGenerator
import capsule.audio.AudioPostCommand
import capsule.audio.AudioPostConfig
import capsule.audio.AudioPostProcessorImpl
import capsule.audio.LoudnormAnalysisParser
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * GBL-019 US-3 — deliverable smoke of the capsule pipeline (pilot).
 *
 * The smoke replays the **production FFmpeg socle** ([ScreenshotPlanner] per
 * slide encode + concat, [Mp4ConversionCommand] WebM→MP4, [VttGenerator]
 * captions) on a reduced, versioned three-slide fixture, then asserts *usage*
 * properties of the MP4 with `ffprobe`: the duration matches the declared sum,
 * the frame is 1920×1080, an audio track is present and the caption file is
 * complete.
 *
 * The fixture carries a **domain defect**: the deck has no narration take at
 * all (TTS `noop`), the exact silent-capsule failure mode CAP-AUDIO-SILENCE was
 * built for. The deliverable must still be playable — a silent narration track
 * is muxed in, and the caption file still names every slide.
 *
 * Limits (reported): [capsule.audio.AudioPostProcessorImpl] cannot *inject* an
 * audio stream into a video that has none (`[0:a]` is a hard ffmpeg
 * requirement), so the silent track is muxed by this harness with the
 * production [ProcessRunner]. Chromium is not required — no screenshot capture
 * is involved.
 *
 * The verdict is recorded as TSV in the `smoke.checksFile` system property file;
 * `writeSmokeReport` derives the verdict and writes `build/smoke/report.json`.
 */
@Tag("smoke")
class CapsuleSmokeTest {
    @field:TempDir
    lateinit var workDir: File

    @Test
    fun `three-slide fixture renders a playable 1080p MP4 with audio and captions`() {
        val started = System.currentTimeMillis()
        val checks = mutableListOf<Check>()

        val slides = fixture("smoke/smoke-deck.tsv")
        assertEquals(3, slides.size, "the fixture must declare three slides")
        val expectedSeconds = slides.sumOf { it.durationSeconds }
        val narrationTakes = workDir.listFiles { file -> file.isFile && file.name.endsWith(".mp3") }.orEmpty()
        checks +=
            Check(
                id = "narration-defect",
                passed = narrationTakes.isEmpty(),
                detail = "narration takes=${narrationTakes.size} (TTS noop — silent capsule defect carried by the fixture)",
            )

        val plan = ScreenshotPlanner.plan(workDir, slides.map { it.durationSeconds })
        plan.slides.forEach { entry ->
            writeSolidPng(entry.pngFile)
            val encoded = ProcessRunner.run(ScreenshotPlanner.ffmpegPngToWebmArgs(entry, VIEWPORT_WIDTH, VIEWPORT_HEIGHT))
            check(encoded.isSuccess) { "ffmpeg png->webm failed (slide ${entry.index}): ${encoded.tail()}" }
        }
        plan.concatListFile.writeText(ScreenshotPlanner.renderConcatList(plan))
        val concat = ProcessRunner.run(ScreenshotPlanner.ffmpegConcatArgs(plan))
        check(concat.isSuccess) { "ffmpeg concat failed: ${concat.tail()}" }
        checks += Check(id = "slides-rendered", passed = plan.slides.size == 3, detail = "slides=${plan.slides.size}")

        val mp4 = workDir.resolve("capsule.mp4")
        val converted = ProcessRunner.run(Mp4ConversionCommand.buildArgv("ffmpeg", plan.finalWebm, mp4, bt709 = false))
        check(converted.isSuccess) { "webm->mp4 conversion failed: ${converted.tail()}" }

        // Silent narration track: the deck produced no take, the deliverable must
        // still carry an audio stream.
        val playable = workDir.resolve("capsule-playable.mp4")
        val muxed =
            ProcessRunner.run(
                "ffmpeg",
                "-y",
                "-i",
                mp4.absolutePath,
                "-f",
                "lavfi",
                "-i",
                "anullsrc=channel_layout=stereo:sample_rate=48000",
                "-shortest",
                "-c:v",
                "copy",
                "-c:a",
                "aac",
                "-b:a",
                "96k",
                playable.absolutePath,
            )
        check(muxed.isSuccess) { "silent narration mux failed: ${muxed.tail()}" }

        val captionFile = workDir.resolve("capsule.vtt")
        captionFile.writeText(VttGenerator().generate(captions(slides)))
        val cues = captionFile.readLines().count { it.contains("-->") }
        checks +=
            Check(
                id = "subtitle-present",
                passed = cues == slides.size,
                detail = "captions=${captionFile.name} cues=$cues (expected ${slides.size})",
            )

        val streams = probeStreams(playable)
        val durationSeconds = MediaProbeUtil.probeDuration(playable)
        checks +=
            Check(
                id = "mp4-duration",
                passed = kotlin.math.abs(durationSeconds - expectedSeconds) <= DURATION_TOLERANCE_SECONDS,
                detail = "duration=${"%.2f".format(durationSeconds)}s expected=${"%.2f".format(expectedSeconds)}s",
            )
        checks +=
            Check(
                id = "mp4-1080p",
                passed = streams.contains("width=$VIEWPORT_WIDTH") && streams.contains("height=$VIEWPORT_HEIGHT"),
                detail = "streams=$streams",
            )
        checks +=
            Check(
                id = "audio-track",
                passed = streams.contains(AUDIO_STREAM_MARKER),
                detail = "audio stream ${if (streams.contains(AUDIO_STREAM_MARKER)) "present" else "missing"}",
            )

        // Issue #4 — loudness is a *usage* property: the production loudnorm
        // path must bring a quiet track to the configured target (measured on
        // the final file, never on an intermediate). The fixture itself is
        // silent (no narration take), so a quiet tone is synthesized and run
        // through the real [AudioPostCommand] + [AudioPostProcessorImpl] on an
        // MP4 (the Remotion container, which also exercises the AAC codec
        // selection fixed in issue #4).
        val quiet = workDir.resolve("quiet-tone.mp4")
        val tone =
            ProcessRunner.run(
                "ffmpeg",
                "-y",
                "-f",
                "lavfi",
                "-i",
                "color=c=black:s=320x240:d=2",
                "-f",
                "lavfi",
                "-i",
                "sine=frequency=440:sample_rate=48000:duration=2",
                "-filter:a",
                "volume=-30dB",
                "-shortest",
                "-c:v",
                "libx264",
                "-c:a",
                "aac",
                quiet.absolutePath,
            )
        check(tone.isSuccess) { "quiet tone fixture generation failed: ${tone.tail()}" }

        val normalized = workDir.resolve("quiet-tone-normalized.mp4")
        val loudnessConfig = AudioPostConfig(bgmEnabled = false, loudnessTarget = -14.0)
        val applied = AudioPostProcessorImpl("ffmpeg").process(quiet, normalized, loudnessConfig)
        val measurement = LoudnormAnalysisParser.parse(
            ProcessRunner.run(AudioPostCommand.loudnormMeasureArgs(normalized, loudnessConfig, "ffmpeg")).output,
        )
        val loudnessOk =
            applied &&
                measurement != null &&
                kotlin.math.abs(measurement.inputI - YOUTUBE_LOUDNESS_TARGET) <= LOUDNESS_TOLERANCE_LU
        checks +=
            Check(
                id = "audio-loudness",
                passed = loudnessOk,
                detail = "input_i=${measurement?.inputI ?: "unmeasured"} LUFS target=$YOUTUBE_LOUDNESS_TARGET±$LOUDNESS_TOLERANCE_LU (applied=$applied)",
            )

        writeChecks(checks, System.currentTimeMillis() - started)

        // Usage property — the file is a playable capsule: right duration, right
        // frame, with narration and captions.
        assertTrue(playable.length() > 0, "the MP4 must not be empty")
        assertTrue(
            kotlin.math.abs(durationSeconds - expectedSeconds) <= DURATION_TOLERANCE_SECONDS,
            "the MP4 duration (${"%.2f".format(durationSeconds)}s) must match the declared sum (${"%.2f".format(expectedSeconds)}s)",
        )
        assertEquals(emptyList(), checks.filterNot { it.passed }, "every smoke check must pass")
    }

    /** One declared slide of the fixture. */
    private data class Slide(
        val id: String,
        val durationSeconds: Double,
        val caption: String,
    )

    private fun fixture(path: String): List<Slide> {
        val resource = javaClass.classLoader.getResource(path) ?: fail("fixture not found on the classpath: $path")
        return File(resource.toURI())
            .readLines()
            .map { it.trimEnd() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line ->
                val fields = line.split('\t')
                require(fields.size >= 3) { "malformed fixture line: '$line'" }
                Slide(fields[0].trim(), fields[1].trim().toDouble(), fields[2].trim())
            }
    }

    private fun captions(slides: List<Slide>): List<SubtitleEntry> {
        var cursor = 0.0
        return slides.mapIndexed { index, slide ->
            val entry = SubtitleEntry(index + 1, cursor, cursor + slide.durationSeconds, slide.caption)
            cursor += slide.durationSeconds
            entry
        }
    }

    /** Flat `key=value` view of the ffprobe streams (no JSON parser needed). */
    private fun probeStreams(file: File): String {
        val result =
            ProcessRunner.run(
                "ffprobe",
                "-v",
                "error",
                "-show_entries",
                "stream=codec_type,width,height",
                "-of",
                "flat",
                file.absolutePath,
            )
        check(result.isSuccess) { "ffprobe failed: ${result.tail()}" }
        return result.output
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(",")
    }

    private fun writeSolidPng(file: File) {
        val image = BufferedImage(VIEWPORT_WIDTH, VIEWPORT_HEIGHT, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.color = Color(15, 27, 51)
            graphics.fillRect(0, 0, VIEWPORT_WIDTH, VIEWPORT_HEIGHT)
        } finally {
            graphics.dispose()
        }
        ImageIO.write(image, "png", file)
    }

    private fun writeChecks(
        checks: List<Check>,
        durationMs: Long,
    ) {
        val target = System.getProperty("smoke.checksFile") ?: return
        val file = File(target)
        file.parentFile?.mkdirs()
        file.writeText(
            buildString {
                appendLine("artifact=mp4")
                appendLine("durationMs=$durationMs")
                checks.forEach { check ->
                    appendLine("${if (check.passed) "PASS" else "FAIL"}\t${check.id}\t${check.detail}")
                }
            },
        )
    }

    private data class Check(
        val id: String,
        val passed: Boolean,
        val detail: String,
    )

    private companion object {
        const val VIEWPORT_WIDTH = 1920
        const val VIEWPORT_HEIGHT = 1080
        const val DURATION_TOLERANCE_SECONDS = 0.5

        /** `ffprobe -of flat` renders the stream type as `codec_type="audio"`. */
        const val AUDIO_STREAM_MARKER = "codec_type=\"audio\""

        /** YouTube normalises around −14 LUFS (issue #4). */
        const val YOUTUBE_LOUDNESS_TARGET = -14.0

        /** The measured integrated loudness must land within ±1 LU of the target. */
        const val LOUDNESS_TOLERANCE_LU = 1.0
    }
}
