import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.dsl.TestExtension
import dev.jellyboost.buildlogic.CheckDistributionClasspathTask
import dev.jellyboost.buildlogic.DISTRIBUTION_DIMENSION
import dev.jellyboost.buildlogic.DISTRIBUTION_FLAVORS
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register

/**
 * The `distribution` flavor dimension: `oss` (no Google Play services, the only flavor that may
 * carry acquisition features) and `play` (the Play Store build, with Chromecast, never acquisition).
 * Applied only to the modules whose code differs per flavor, and to `:baselineprofile`, which must
 * mirror the flavors of the app it profiles. Unflavored modules are resolved per consumer variant.
 *
 * On an application it also registers the classpath gates (`checkDistributionClasspaths`).
 */
class AndroidDistributionConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.withPlugin("com.android.application") {
                extensions.configure<ApplicationExtension> {
                    flavorDimensions += DISTRIBUTION_DIMENSION
                    DISTRIBUTION_FLAVORS.forEach { name ->
                        productFlavors.create(name) { dimension = DISTRIBUTION_DIMENSION }
                    }
                }
                registerUnitTestAlias()
                registerClasspathGates()
            }
            pluginManager.withPlugin("com.android.library") {
                extensions.configure<LibraryExtension> {
                    flavorDimensions += DISTRIBUTION_DIMENSION
                    DISTRIBUTION_FLAVORS.forEach { name ->
                        productFlavors.create(name) { dimension = DISTRIBUTION_DIMENSION }
                    }
                }
                registerUnitTestAlias()
            }
            pluginManager.withPlugin("com.android.test") {
                extensions.configure<TestExtension> {
                    flavorDimensions += DISTRIBUTION_DIMENSION
                    DISTRIBUTION_FLAVORS.forEach { name ->
                        productFlavors.create(name) { dimension = DISTRIBUTION_DIMENSION }
                    }
                }
            }
        }
    }
}

/**
 * The gate runs the unqualified `testDebugUnitTest`, which Gradle matches per project by name; a
 * flavored module has only `test<Flavor>DebugUnitTest`, so without this alias its tests would be
 * skipped without a word (the same hazard `:core:common`'s alias closes for a JVM module).
 */
private fun Project.registerUnitTestAlias() {
    tasks.register("testDebugUnitTest") {
        description = "Debug unit tests of every distribution flavor."
        group = "verification"
        dependsOn(DISTRIBUTION_FLAVORS.map { "test${it.replaceFirstChar(Char::uppercaseChar)}DebugUnitTest" })
    }
}

/**
 * `oss` must resolve no Google Play services or Firebase artifact at all; `play` must resolve none
 * of the acquisition modules, which are reachable only through `ossImplementation`.
 */
private fun Project.registerClasspathGates() {
    val gates =
        listOf("oss", "play").flatMap { flavor ->
            listOf("Debug", "Release").map { buildType ->
                val variant = flavor + buildType
                val configurationName = "${variant}RuntimeClasspath"
                tasks.register<CheckDistributionClasspathTask>(
                    "check${variant.replaceFirstChar(Char::uppercaseChar)}DistributionClasspath",
                ) {
                    description = "Fails if $configurationName holds an artifact the $flavor flavor must not ship."
                    group = "verification"
                    variantName.set(variant)
                    components.set(
                        configurations
                            .named(configurationName)
                            .flatMap { it.incoming.resolutionResult.rootComponent }
                            .map(::componentCoordinates),
                    )
                    if (flavor == "oss") {
                        forbiddenGroupPrefixes.set(OSS_FORBIDDEN_GROUP_PREFIXES)
                        forbiddenProjects.set(emptyList())
                    } else {
                        forbiddenGroupPrefixes.set(emptyList())
                        forbiddenProjects.set(ACQUISITION_PROJECTS)
                    }
                    report.set(layout.buildDirectory.file("reports/distribution/$variant.txt"))
                }
            }
        }
    tasks.register("checkDistributionClasspaths") {
        description = "Every distribution classpath gate: no GMS/Firebase in oss, no acquisition module in play."
        group = "verification"
        dependsOn(gates)
    }
    tasks.named("check") { dependsOn("checkDistributionClasspaths") }
}

/** Every component reachable from [root], as `group:module` or `project :path`. */
private fun componentCoordinates(root: ResolvedComponentResult): List<String> {
    val seen = LinkedHashSet<ResolvedComponentResult>()
    val pending = ArrayDeque(listOf(root))
    while (pending.isNotEmpty()) {
        val next = pending.removeFirst()
        if (!seen.add(next)) continue
        next.dependencies
            .filterIsInstance<ResolvedDependencyResult>()
            .forEach { pending.addLast(it.selected) }
    }
    return seen
        .drop(1)
        .mapNotNull { component ->
            when (val id = component.id) {
                is ModuleComponentIdentifier -> "${id.group}:${id.module}"
                is ProjectComponentIdentifier -> "project ${id.projectPath}"
                else -> null
            }
        }.distinct()
        .sorted()
}

private val OSS_FORBIDDEN_GROUP_PREFIXES = listOf("com.google.android.gms", "com.google.firebase")

/** The acquisition modules (M15 waves 4–5); an entry may name a module that does not exist yet. */
private val ACQUISITION_PROJECTS = listOf(":feature:discover")
