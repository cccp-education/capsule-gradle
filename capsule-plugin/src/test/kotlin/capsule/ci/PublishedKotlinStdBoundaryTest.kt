package capsule.ci

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Publication guards for issue #5 — a Gradle plugin must not force a Kotlin line
 * (nor a platform that does) onto the consumer's buildscript classpath.
 *
 * Reproduction (Gradle 9.9.4 + Kotlin 2.4.21 + `build.gradle.kts`) failed on
 * three published sources of `kotlin-stdlib 2.5.0`:
 * 1. `implementation(kotlin("stdlib-jdk8"))` → a published constraint;
 * 2. `implementation(platform("workspace-bom"))` → the BOM's own 2.5.0 constraint;
 * 3. `codebase-plugin` → a transitive `kotlin-stdlib-jdk8:2.5.0`.
 *
 * The fix is: `compileOnly` the stdlib, keep the BOM build-time only (and pin
 * the libs that relied on it for versions), and exclude the stdlib from the
 * `codebase-plugin` dependency. These guards lock all three decisions.
 */
class PublishedKotlinStdBoundaryTest {
    private val build = File("build.gradle.kts").readText()
    private val catalog = File("gradle/libs.versions.toml").readText()

    @Test
    fun `the Kotlin stdlib is compileOnly, never published`() {
        assertTrue(
            build.contains("compileOnly(kotlin(\"stdlib-jdk8\"))"),
            "kotlin-stdlib-jdk8 must stay compileOnly (issue #5)",
        )
        assertFalse(
            Regex("""\b(implementation|api)\(kotlin\("stdlib""").containsMatchIn(build),
            "kotlin-stdlib must never be published (a Kotlin consumer pins its own line)",
        )
    }

    @Test
    fun `the workspace BOM is build-time only, never published`() {
        assertTrue(
            build.contains("compileOnly(platform("),
            "the workspace BOM must stay compileOnly (issue #5)",
        )
        assertFalse(
            build.contains("implementation(platform("),
            "publishing the BOM puts its kotlin-stdlib constraint on the consumer classpath",
        )
    }

    @Test
    fun `codebase-plugin does not drag a Kotlin stdlib into consumers`() {
        assertTrue(
            build.contains("exclude(group = \"org.jetbrains.kotlin\", module = \"kotlin-stdlib\")"),
            "codebase-plugin's kotlin-stdlib transitive must be excluded (issue #5)",
        )
        assertTrue(
            build.contains("module = \"kotlin-stdlib-jdk8\""),
            "codebase-plugin's kotlin-stdlib-jdk8 transitive must be excluded (issue #5)",
        )
    }

    @Test
    fun `libraries that relied on the BOM for a version are now pinned`() {
        assertTrue(catalog.contains("version.ref = \"langchain4j\""), "langchain4j must be pinned")
        assertTrue(catalog.contains("version.ref = \"coroutines\""), "kotlinx-coroutines-core must be pinned")
    }
}
