package capsule

import capsule.distribution.AggregateCampaignAnalyticsTask
import capsule.distribution.PlanCampaignCalendarTask
import capsule.distribution.PublishCampaignToTikTokTask
import org.gradle.api.Project

/**
 * GBL-002-DIST-EXTRACT — registrar of the distribution tasks.
 *
 * The TikTok publication, the editorial calendar and the read-only analytics
 * aggregate used to live in the runner `buildSrc` (`runner.distribution`, N3).
 * They depend on the capsule `CampaignBundle` and on the network, so they now
 * belong to the capsule N2 domain [capsule.distribution]; the runner only wires
 * the `-P` properties and invokes these tasks by their stable names.
 */
internal object CapsuleDistributionRegistrar {
    /** Registers every distribution task on [project]. */
    fun register(project: Project) {
        project.registerPublishCampaignToTikTokTask()
        project.registerPlanCampaignCalendarTask()
        project.registerAggregateCampaignAnalyticsTask()
        project.registerDistributionOrdering()
    }

    private fun Project.registerPublishCampaignToTikTokTask() {
        tasks.register("publishCampaignToTikTok", PublishCampaignToTikTokTask::class.java) { task ->
            task.group = "distribution"
            task.description =
                "GBL-002-1 — distribute a CampaignBundle cell to TikTok (opt-in, degraded without network/credentials)"
            task.publishEnabled.set((findProperty("publishTikTok") as String?)?.toBoolean() ?: false)
            task.strict.set((findProperty("tiktokStrict") as String?)?.toBoolean() ?: false)
            // GBL-002-4 — mock without credentials (`-PtiktokMock=true`), report marked mock=true.
            task.mock.set((findProperty("tiktokMock") as String?)?.toBoolean() ?: false)
            task.language.set((findProperty("tiktokLanguage") as String?) ?: "fr")
            (findProperty("tiktokManifest") as String?)?.let {
                task.manifestFile.set(layout.projectDirectory.file(it))
            }
            task.credentialsFile.set(layout.projectDirectory.file((findProperty("tiktokCredentials") as String?) ?: "tiktok.yaml"))
            (findProperty("tiktokOutput") as String?)?.let {
                task.outputFile.set(layout.projectDirectory.file(it))
            } ?: task.outputFile.set(layout.buildDirectory.file("distribution/tiktok-publication.json"))
        }
    }

    private fun Project.registerPlanCampaignCalendarTask() {
        tasks.register("planCampaignCalendar", PlanCampaignCalendarTask::class.java) { task ->
            task.group = "distribution"
            task.description =
                "GBL-002-2 — plan the editorial calendar from CampaignBundle cells (deterministic, skips published)"
            (findProperty("calendarManifest") as String?)?.let {
                task.manifestFile.set(layout.projectDirectory.file(it))
            }
            (findProperty("calendarPublished") as String?)?.let { path ->
                val file = layout.projectDirectory.file(path).asFile
                if (file.isDirectory) {
                    task.publishedReports.from(fileTree(file) { it.include("*.json") })
                } else {
                    task.publishedReports.from(file)
                }
            }
            val defaultStart =
                java.time.LocalDate
                    .now()
                    .toString()
            task.start.set((findProperty("calendarStart") as String?) ?: defaultStart)
            task.perWeek.set(((findProperty("calendarPerWeek") as String?) ?: "3").toInt())
            task.outputFile.set(layout.buildDirectory.file("distribution/campaign-calendar.json"))
        }
    }

    private fun Project.registerAggregateCampaignAnalyticsTask() {
        tasks.register("aggregateCampaignAnalytics", AggregateCampaignAnalyticsTask::class.java) { task ->
            task.group = "distribution"
            task.description = "GBL-002-3 — read-only aggregate of the distribution reports (ALGER/Brooklin Flow)"
            val reportsPath = findProperty("analyticsReports") as String?
            if (reportsPath != null) {
                val file = layout.projectDirectory.file(reportsPath).asFile
                if (file.isDirectory) {
                    task.reportFiles.from(fileTree(file) { it.include("*.json") })
                } else {
                    task.reportFiles.from(file)
                }
            } else {
                task.reportFiles.from(
                    fileTree(layout.buildDirectory.dir("distribution")) {
                        it.include("*.json")
                        it.exclude("campaign-calendar.json")
                        it.exclude("campaign-analytics.json")
                    },
                )
            }
            task.outputFile.set(layout.buildDirectory.file("distribution/campaign-analytics.json"))
        }
    }

    // GBL-002 — ordering: analytics reads the reports produced by the publishers,
    // and the calendar may read a publication report. Explicit ordering avoids
    // Gradle's implicit-dependency validation on build/distribution.
    private fun Project.registerDistributionOrdering() {
        tasks.matching { it.name == "planCampaignCalendar" }.configureEach {
            it.mustRunAfter("publishCampaignToTikTok")
        }
        tasks.matching { it.name == "aggregateCampaignAnalytics" }.configureEach {
            it.mustRunAfter("publishCampaignToTikTok", "planCampaignCalendar")
        }
    }
}
