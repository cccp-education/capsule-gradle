package capsule

import capsule.feed.CapsuleScript
import capsule.feed.SlideSegment
import org.gradle.testfixtures.ProjectBuilder
import video.kernel.TextToSpeech
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TtsErrorHandlingTest {
    @org.junit.jupiter.api.io.TempDir
    lateinit var tempDir: File

    private fun newTask(): CapsuleVideoTask {
        val project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        val ext = CapsuleExtension(project.objects)
        ext.ttsEngine.set("noop")
        ext.outputDir.set("capsule")
        val task = project.tasks.register("generateCapsuleVideo", CapsuleVideoTask::class.java).get()
        task.capsuleExtension = ext
        return task
    }

    private fun script(vararg titles: String): CapsuleScript =
        CapsuleScript(
            name = "test",
            segments = titles.mapIndexed { i, t -> SlideSegment(i + 1, t, "$t note.") },
        )

    @Test
    fun `synthesizeTtsForScript returns failed slide indices when synthesis fails`() {
        val task = newTask()
        val audioDir = File(tempDir, "audio").also { it.mkdirs() }
        val parsed = script("OK", "Fail", "AlsoOK")
        val failingEngine =
            object : TextToSpeech {
                override fun synthesize(
                    text: String,
                    output: File,
                ): Boolean {
                    if (text.contains("Fail")) return false
                    output.parentFile.mkdirs()
                    output.writeText("# $text")
                    return true
                }
            }

        val failed = task.synthesizeTtsForScript(parsed, audioDir, failingEngine)

        assertEquals(listOf(2), failed, "Failed slide index 2 should be reported")
    }

    @Test
    fun `synthesizeTtsForScript retries once before skipping a failing slide`() {
        val task = newTask()
        val audioDir = File(tempDir, "audio").also { it.mkdirs() }
        val parsed = script("Fail")
        val attempts = AtomicInteger(0)
        val failingEngine =
            object : TextToSpeech {
                override fun synthesize(
                    text: String,
                    output: File,
                ): Boolean {
                    attempts.incrementAndGet()
                    return false
                }
            }

        val failed = task.synthesizeTtsForScript(parsed, audioDir, failingEngine)

        assertEquals(2, attempts.get(), "Failing slide should be attempted twice (1 retry)")
        assertEquals(listOf(1), failed, "Slide should be reported as failed after retry")
    }

    @Test
    fun `synthesizeTtsForScript succeeds on retry when first attempt fails`() {
        val task = newTask()
        val audioDir = File(tempDir, "audio").also { it.mkdirs() }
        val parsed = script("Flaky")
        val attempts = AtomicInteger(0)
        val flakyEngine =
            object : TextToSpeech {
                override fun synthesize(
                    text: String,
                    output: File,
                ): Boolean {
                    if (attempts.incrementAndGet() == 1) return false
                    output.parentFile.mkdirs()
                    output.writeText("# $text")
                    return true
                }
            }

        val failed = task.synthesizeTtsForScript(parsed, audioDir, flakyEngine)

        assertEquals(emptyList(), failed, "No failed slides after successful retry")
        assertTrue(audioDir.resolve("slide-01.mp3").exists(), "MP3 should exist after retry success")
    }

    @Test
    fun `synthesizeTtsForScript returns empty list when all slides succeed`() {
        val task = newTask()
        val audioDir = File(tempDir, "audio").also { it.mkdirs() }
        val parsed = script("A", "B")
        val okEngine =
            object : TextToSpeech {
                override fun synthesize(
                    text: String,
                    output: File,
                ): Boolean {
                    output.parentFile.mkdirs()
                    output.writeText("# $text")
                    return true
                }
            }

        val failed = task.synthesizeTtsForScript(parsed, audioDir, okEngine)

        assertEquals(emptyList(), failed, "No failed slides when all succeed")
    }
}
