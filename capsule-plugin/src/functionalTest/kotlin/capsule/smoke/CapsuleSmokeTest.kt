package capsule.smoke

import capsule.MediaProbeUtil
import capsule.Mp4ConversionCommand
import capsule.ProcessRunner
import capsule.RemotionCaptureImpl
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
        val measurement =
            LoudnormAnalysisParser.parse(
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

        // Issue #7 — Remotion overflow is a *render* property: the CSS line-clamp
        // must keep a long caption/figure inside the safe area. A unit test can
        // only read the template; the defect (a block growing over its neighbour)
        // is invisible until the MP4 is rendered. Fixture: one slide, no Manim,
        // a ~360-char caption and a 23-char figure. Measured on the production
        // composition: clamped = 508 px of text, unclamped = 907 px.
        if (!ProcessRunner.probe("node", "--version")) {
            checks += Check("remotion-overflow", false, "node not available (the smoke job must install Node)")
        } else {
            val remotionDir = workDir.resolve("remotion")
            val remotionOut = workDir.resolve("remotion-out").also { it.mkdirs() }
            val deck = workDir.resolve("remotion-overflow-deck.html").apply { writeText(remotionOverflowDeck()) }
            try {
                RemotionCaptureImpl(remotionDir, "node", concurrency = 1, fps = REMOTION_FPS).capture(
                    deckHtmlPath = deck.absolutePath,
                    outputDir = remotionOut,
                    viewportWidth = VIEWPORT_WIDTH,
                    viewportHeight = VIEWPORT_HEIGHT,
                    slideDurations = listOf(REMOTION_SECONDS),
                )
                val mp4 = remotionOut.resolve("capsule.mp4")
                val png = workDir.resolve("remotion-overflow.png")
                val extracted =
                    ProcessRunner.run(
                        "ffmpeg",
                        "-y",
                        "-ss",
                        "2",
                        "-i",
                        mp4.absolutePath,
                        "-frames:v",
                        "1",
                        png.absolutePath,
                    )
                check(extracted.isSuccess) { "frame extraction failed: ${extracted.tail()}" }
                val textHeight = textBlockHeight(png)
                checks +=
                    Check(
                        id = "remotion-overflow",
                        passed = textHeight in 1..MAX_TEXT_BLOCK_PX,
                        detail = "text block height=${textHeight}px (expected ≤ $MAX_TEXT_BLOCK_PX; unclamped ≈ 907)",
                    )
            } catch (e: Exception) {
                checks += Check("remotion-overflow", false, "Remotion render failed: ${e.message}")
            }
        }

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

    /**
     * Deterministic overflow fixture (issue #7): one slide, no Manim, a long
     * caption (~360 chars) and a 23-char figure. The composition's `line-clamp`
     * must keep the whole text block inside the safe area.
     */
    private fun remotionOverflowDeck(): String {
        val longCaption =
            "Le contenu de cette capsule doit rester dans sa colonne sans jamais chevaucher le bloc suivant. "
                .repeat(6)
                .trim()
        return """
            <html><head><style>
            .reveal .slides section { position: relative; width: 100%; height: 100%; }
            .kicker { font-size: 1.4rem; color: #8ab4f8; letter-spacing: .2em; }
            .lede { font-size: 2.4rem; line-height: 1.3; color: #ffffff; }
            .stat { font-size: 7rem; line-height: 1.05; color: #ffffff; font-weight: 700; }
            .statlabel { font-size: 1.2rem; color: #99aabb; }
            </style></head><body>
            <div class="reveal"><div class="slides">
            <section>
              <div class="kicker">ISSUE 7</div>
              <p class="lede" data-at="0.3">$longCaption</p>
              <div class="stat" data-at="0.3">12 345 678 901 234 567</div>
              <div class="statlabel">légende de contrôle</div>
            </section>
            </div></div></body></html>
            """.trimIndent()
    }

    /**
     * Vertical extent (px) of the bright pixels (text) in the left text column,
     * above the bottom safe area. Measured on the real composition: clamped
     * ≈ 508 px, unclamped ≈ 907 px.
     */
    private fun textBlockHeight(png: File): Int {
        val image = ImageIO.read(png) ?: return 0
        val maxX = (image.width * TEXT_COLUMN_FRACTION).toInt()
        val maxY = (image.height * TEXT_SAFE_FRACTION).toInt()
        var top = -1
        var bottom = -1
        for (y in 0 until maxY) {
            var hasText = false
            var x = 0
            while (x < maxX && !hasText) {
                val rgb = image.getRGB(x, y)
                val r = (rgb shr 16) and 0xFF
                val g = (rgb shr 8) and 0xFF
                val b = rgb and 0xFF
                val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
                if (luminance > TEXT_LUMINANCE) hasText = true
                x++
            }
            if (hasText) {
                if (top < 0) top = y
                bottom = y
            }
        }
        return if (top < 0) 0 else bottom - top + 1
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

        /** Issue #7 — Remotion fixture: 3 s at 15 fps (45 frames). */
        const val REMOTION_FPS = 15
        const val REMOTION_SECONDS = 3.0

        /** Clamped text block ≈ 508 px, unclamped ≈ 907 px: 650 discriminates. */
        const val MAX_TEXT_BLOCK_PX = 650

        /** Text column (40% + margin) and bottom safe area. */
        const val TEXT_COLUMN_FRACTION = 0.45
        const val TEXT_SAFE_FRACTION = 0.93

        /** Luminance (0..255) above which a pixel counts as text (≈ 60%). */
        const val TEXT_LUMINANCE = 153.0
    }
}
