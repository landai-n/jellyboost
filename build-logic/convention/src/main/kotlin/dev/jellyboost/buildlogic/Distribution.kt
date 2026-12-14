package dev.jellyboost.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

internal const val DISTRIBUTION_DIMENSION = "distribution"

/** `oss` first: it is the flavor whose absence of GMS is a gate, and the one listed first in docs. */
internal val DISTRIBUTION_FLAVORS = listOf("oss", "play")

/**
 * Fails when a variant's resolved runtime classpath holds a forbidden artifact group or project.
 * The report lists the whole classpath on success, so the evidence survives the run.
 */
@CacheableTask
abstract class CheckDistributionClasspathTask : DefaultTask() {
    @get:Input
    abstract val variantName: Property<String>

    /** `group:module` for external artifacts, `project :path` for projects. */
    @get:Input
    abstract val components: ListProperty<String>

    @get:Input
    abstract val forbiddenGroupPrefixes: ListProperty<String>

    @get:Input
    abstract val forbiddenProjects: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val all = components.get()
        val groups = forbiddenGroupPrefixes.get()
        val projects = forbiddenProjects.get().map { "project $it" }
        val offending =
            all.filter { coordinate ->
                val group = coordinate.substringBefore(':')
                coordinate in projects || groups.any { prefix -> group == prefix || group.startsWith("$prefix.") }
            }
        val variant = variantName.get()
        report.get().asFile.writeText(
            buildString {
                appendLine("$variant runtime classpath: ${all.size} components")
                appendLine("forbidden groups: $groups")
                appendLine("forbidden projects: ${forbiddenProjects.get()}")
                appendLine("offending: $offending")
                all.forEach { appendLine(it) }
            },
        )
        if (offending.isNotEmpty()) {
            throw GradleException(
                "The $variant runtime classpath holds what this distribution must not ship: " +
                    offending.joinToString() + ". See DECISIONS.md 2026-12-14 (distribution flavors).",
            )
        }
    }
}
