package capsule

import capsule.feed.CapsuleScriptReader
import capsule.multilang.MultiLanguageResolver
import capsule.voice.PronunciationLexicon
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import video.kernel.TextToSpeech
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

@DisableCachingByDefault(because = "Filesystem-bound: reads script files and writes TTS placeholder audio")
public open class CapsuleBuildTask : DefaultTask() {
    @get:OutputDirectory
    public val outputDir: DirectoryProperty = project.objects.directoryProperty()

    @get:Internal
    internal var capsuleExtension: CapsuleExtension
        get() = capsuleExtensionCache ?: project.extensions.getByType(CapsuleExtension::class.java).also { capsuleExtensionCache = it }
        set(value) {
            capsuleExtensionCache = value
        }

    private var capsuleExtensionCache: CapsuleExtension? = null

    init {
        outputDir.convention(project.layout.buildDirectory.dir("capsule"))
    }

    @get:Internal
    internal var ttsEngine: TextToSpeech? = null

    private fun resolveTtsEngine(): TextToSpeech {
        if (ttsEngine != null) return ttsEngine!!

        val configuredEngine = capsuleExtension.ttsEngine.get()
        val langCode = capsuleExtension.ttsLanguage.get()
        val resolvedLanguage = MultiLanguageResolver.resolve(langCode)?.language

        return when (configuredEngine.lowercase()) {
            "piper" -> {
                val piperPath = capsuleExtension.piperExecutablePath.get()
                val voice = capsuleExtension.ttsVoice.get()
                val engine = PiperTtsEngine(piperPath, voice, language = resolvedLanguage)
                if (engine.isAvailable()) {
                    logger.lifecycle("TTS engine: piper → {}", piperPath)
                    engine
                } else if (capsuleExtension.ttsFallbackEnabled.get()) {
                    logger.warn("Piper not available at {}, falling back to noop placeholder", piperPath)
                    StrictModeGuard.requireAvailable(
                        strict = capsuleExtension.strictMode.get(),
                        engineName = "piper",
                        isAvailable = false,
                        path = piperPath,
                    )
                    NoOpTtsEngine()
                } else {
                    throw TtsException("Piper not available at: $piperPath and fallback is disabled")
                }
            }
            "espeak" -> {
                val voice = capsuleExtension.espeakVoice.get()
                val speed = capsuleExtension.espeakSpeed.get()
                val engine = EspeakTtsEngine(voice = voice, speed = speed, language = resolvedLanguage)
                if (engine.isAvailable()) {
                    logger.lifecycle("TTS engine: espeak (voice={}, speed={})", voice, speed)
                    engine
                } else {
                    logger.warn("espeak not available, falling back to noop placeholder")
                    StrictModeGuard.requireAvailable(
                        strict = capsuleExtension.strictMode.get(),
                        engineName = "espeak",
                        isAvailable = false,
                        path = "espeak",
                    )
                    NoOpTtsEngine()
                }
            }
            "fish", "fish-audio" -> {
                val keys =
                    CapsuleConfigLoader.loadFishAudio(
                        project.file(capsuleExtension.fishAudioConfigPath.get()),
                    )
                val params =
                    FishAudioParams(
                        voice = capsuleExtension.ttsFishVoice.get(),
                        model = capsuleExtension.ttsFishModel.get(),
                        format = capsuleExtension.ttsFishFormat.get(),
                        temperature = capsuleExtension.ttsFishTemperature.get(),
                        topP = capsuleExtension.ttsFishTopP.get(),
                        endpoint = capsuleExtension.ttsFishEndpoint.get(),
                    )
                val engine =
                    FishAudioTtsEngine(
                        params,
                        keys,
                        ffmpegPath = capsuleExtension.ffmpegExecutablePath.get(),
                    )
                if (engine.isAvailable()) {
                    logger.lifecycle("TTS engine: fish (voice={})", params.voice)
                    engine
                } else {
                    logger.warn(
                        "Fish Audio: no key in {} — falling back to noop placeholder",
                        capsuleExtension.fishAudioConfigPath.get(),
                    )
                    StrictModeGuard.requireAvailable(
                        strict = capsuleExtension.strictMode.get(),
                        engineName = "fish",
                        isAvailable = false,
                        path = capsuleExtension.fishAudioConfigPath.get(),
                    )
                    NoOpTtsEngine()
                }
            }
            "noop" -> {
                logger.lifecycle("TTS engine: noop (placeholder)")
                NoOpTtsEngine()
            }
            else -> {
                logger.warn("Unknown TTS engine '{}', using noop placeholder", configuredEngine)
                NoOpTtsEngine()
            }
        }
    }

    @TaskAction
    public fun execute() {
        val scriptDir = CapsuleFactory.resolveScriptDir(project, capsuleExtension)
        val scripts = CapsuleFactory.readScriptFiles(scriptDir)

        if (scripts.isEmpty()) {
            logger.warn("No capsule scripts to process. Skipping TTS generation.")
            return
        }

        val outDir =
            project.layout.buildDirectory
                .dir(
                    capsuleExtension.outputDir.get(),
                ).get()
                .asFile
        outDir.mkdirs()

        val engine = resolveTtsEngine()
        logger.lifecycle("TTS engine: {}", ttsEngineName(engine))

        // PRT-01 — "dit / lu": when enabled, the voice speaks the pronunciation form
        // (acronyms spelled, symbols expanded) and the cache is indexed on the
        // spoken text (a sidecar `<file>.key`), so editing a pronunciation
        // re-synthesises only the affected takes.
        val pronunciation = capsuleExtension.ttsPronunciationEnabled.get()
        if (pronunciation) {
            logger.lifecycle("TTS pronunciation (dit/lu) enabled — cache indexed on the spoken text")
        }

        val cores = Runtime.getRuntime().availableProcessors()
        val executor = Executors.newFixedThreadPool(cores)
        val synthesized = AtomicInteger(0)
        val skipped = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val futures = mutableListOf<Future<*>>()

        for (script in scripts) {
            val parsed = CapsuleScriptReader.read(script)
            val deckOutputDir = outDir.resolve(parsed.name)
            deckOutputDir.mkdirs()

            for (seg in parsed.segments) {
                val idx = String.format("%02d", seg.index)
                val ttsFile = deckOutputDir.resolve("slide-$idx.mp3")
                val spoken = if (pronunciation) PronunciationLexicon.spoken(seg.narration) else seg.narration
                // La clé est désormais toujours calculée : sans prononciation, une
                // narration modifiée gardait sa prise périmée tant que le mp3
                // n'était pas supprimé à la main.
                val cacheKey = PronunciationLexicon.cacheKey(spoken)

                futures.add(
                    executor.submit {
                        // Une narration déjà présente est respectée, comme le fait
                        // CapsuleVideoTask : elle vient d'un moteur externe (voix
                        // clonée, prise retenue à la main) que ce moteur local ne
                        // sait pas reproduire. Sans ce garde-fou, la relance du
                        // rendu remplace en silence la voix par le repli piper, et
                        // rien dans le journal ne dit qu'une piste a été perdue.
                        // PRT-01 : le cache n'est « frais » que si la clé du texte
                        // dit correspond (mode prononciation), sinon on conserve
                        // l'existant comme avant.
                        if (ttsFile.exists() && ttsFile.length() > 0 && cacheFresh(ttsFile, cacheKey, pronunciation)) {
                            skipped.incrementAndGet()
                            logger.lifecycle("  TTS ↷ {} (déjà présent, conservé)", ttsFile.name)
                            return@submit
                        }
                        if (engine.synthesize(spoken, ttsFile)) {
                            writeCacheKey(ttsFile, cacheKey)
                            synthesized.incrementAndGet()
                            logger.lifecycle("  TTS → {} ({} chars)", ttsFile.name, spoken.length)
                        } else {
                            failed.incrementAndGet()
                            logger.error("  TTS FAILED slide {}", seg.index)
                        }
                    },
                )
            }
        }

        // `shutdown()` doit être atteint même si un `get()` lève : sans le
        // `finally`, un échec inattendu laissait le pool de threads — non
        // démons — vivant dans le démon Gradle, qui ne rendait plus la main.
        try {
            futures.forEach { it.get() }
        } finally {
            executor.shutdown()
        }

        if (failed.get() > 0 && !capsuleExtension.ttsFallbackEnabled.get()) {
            throw TtsException("${failed.get()} TTS synthesis failures (fallback disabled)")
        }

        logger.lifecycle(
            "TTS generation: {} synthesized, {} kept, {} failed, {} engine, {} cores",
            synthesized.get(),
            skipped.get(),
            failed.get(),
            ttsEngineName(engine),
            cores,
        )
    }

    /**
     * A-2 — the engines implement the N1 [TextToSpeech] port; `name()` is an
     * additive auto-description kept off the port, recovered here for logging.
     */
    private fun ttsEngineName(engine: TextToSpeech): String =
        when (engine) {
            is PiperTtsEngine -> "piper"
            is EspeakTtsEngine -> "espeak"
            is FishAudioTtsEngine -> "fish"
            is NoOpTtsEngine -> "noop"
            else -> "custom"
        }

    /**
     * PRT-01 — whether an existing take may be reused.
     *
     * - A sidecar `<file>.key` exists: reuse only when it matches [cacheKey], so an
     *   edited narration is re-synthesised (both modes).
     * - No sidecar, pronunciation mode: not fresh (unchanged PRT-01 behaviour).
     * - No sidecar, plain mode: reused — a take written by an external engine
     *   (cloned voice, hand-picked take) is never overwritten.
     */
    internal fun cacheFresh(
        ttsFile: File,
        cacheKey: String,
        pronunciation: Boolean,
    ): Boolean {
        val keyFile = File(ttsFile.parentFile, ttsFile.name + CACHE_KEY_SUFFIX)
        if (!keyFile.isFile) return !pronunciation
        return keyFile.readText().trim() == cacheKey
    }

    /** PRT-01 — records the spoken-text key next to the synthesised take. */
    private fun writeCacheKey(
        ttsFile: File,
        cacheKey: String,
    ) {
        File(ttsFile.parentFile, ttsFile.name + CACHE_KEY_SUFFIX).writeText(cacheKey)
    }

    public companion object {
        /** PRT-01 — sidecar suffix holding the spoken-text cache key. */
        public const val CACHE_KEY_SUFFIX: String = ".key"
    }
}
