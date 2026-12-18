package capsule.remotion

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guard for the bundled Remotion composition against text overflow (issue #7).
 *
 * A key figure longer than ~18 characters, or a caption longer than ~30, wrapped
 * and overlapped its neighbours in the rendered MP4 — a defect invisible to the
 * unit tests and to the browser preview (the composition is narrower). The
 * template must constrain the text column: bounded width, clean wrapping, and a
 * line clamp with ellipsis so a block can never grow over its neighbour.
 *
 * Resource-contract test: reads the template shipped in the jar. No Node, no
 * browser — mirror of [CapsuleThemeTemplateTest].
 */
class CapsuleOverflowTemplateTest {
    private fun capsuleSource(): String =
        javaClass.classLoader
            .getResourceAsStream("capsule/remotion/src/Capsule.jsx")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("capsule/remotion/src/Capsule.jsx missing from the test classpath")

    @Test
    fun `text column is bounded and wraps cleanly`() {
        val source = capsuleSource()
        assertTrue(source.contains("max-width: 40%"), "the text column must stay bounded")
        assertTrue(source.contains("overflow-wrap: anywhere"), "long words must wrap instead of overflowing")
        assertTrue(source.contains("word-break: break-word"), "long tokens must break at character boundaries")
    }

    @Test
    fun `captions and key figures are line-clamped with an ellipsis`() {
        val source = capsuleSource()
        assertTrue(source.contains("-webkit-line-clamp: 4"), "captions (lede) must be capped at four lines")
        assertTrue(source.contains("-webkit-line-clamp: 2"), "key figures (stat) must be capped at two lines")
        assertTrue(source.contains("text-overflow: ellipsis"), "clamped text must end with an ellipsis")
        assertTrue(source.contains("overflow: hidden"), "a clamped block must not paint outside its box")
    }
}
