import com.android.build.api.dsl.AndroidSourceSet
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.dsl.TestExtension
import dev.jellyboost.buildlogic.CheckDistributionClasspathTask
import dev.jellyboost.buildlogic.DISTRIBUTION_DIMENSION
import dev.jellyboost.buildlogic.DISTRIBUTION_FLAVORS
import dev.jellyboost.buildlogic.FULL_FLAVOR_SOURCES
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register

/**
 * The `distribution` flavor dimension: `oss` (no Google Play services, acquisition features), `play`
 * (the Play Store build, with Chromecast, never acquisition) and `full` (Chromecast and acquisition,
 * never the Play Store; compiled from the other two flavors' directories, see [FULL_FLAVOR_SOURCES]).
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
                    reuseFullFlavorSources(sourceSets)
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
                    reuseFullFlavorSources(sourceSets)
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

private fun Project.reuseFullFlavorSources(sourceSets: NamedDomainObjectContainer<out AndroidSourceSet>) {
    val reused = FULL_FLAVOR_SOURCES[path] ?: return
    // `manifest.srcFile` replaces `src/full/AndroidManifest.xml` rather than adding to it.
    check(!file("src/full/AndroidManifest.xml").exists()) {
        "$path: src/full/AndroidManifest.xml would be ignored; put it in src/${reused.main}/ instead."
    }
    sourceSets.named("full") {
        kotlin.srcDir("src/${reused.main}/kotlin")
        res.srcDir("src/${reused.main}/res")
        assets.srcDir("src/${reused.main}/assets")
        resources.srcDir("src/${reused.main}/resources")
        manifest.srcFile("src/${reused.main}/AndroidManifest.xml")
    }
    reused.tests?.let { tests ->
        sourceSets.named("testFull") { kotlin.srcDir("src/$tests/kotlin") }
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
 * of the acquisition modules, which are reachable only through `ossImplementation` and
 * `fullImplementation`; `full` must resolve both, so it cannot silently lose either feature set.
 */
private fun Project.registerClasspathGates() {
    val gates =
        DISTRIBUTION_FLAVORS.flatMap { flavor ->
            listOf("Debug", "Release").map { buildType ->
                val variant = flavor + buildType
                val configurationName = "${variant}RuntimeClasspath"
                tasks.register<CheckDistributionClasspathTask>(
                    "check${variant.replaceFirstChar(Char::uppercaseChar)}DistributionClasspath",
                ) {
                    description =
                        "Fails if $configurationName holds what $flavor must not ship, or lacks what it must."
                    group = "verification"
                    variantName.set(variant)
                    components.set(
                        configurations
                            .named(configurationName)
                            .flatMap { it.incoming.resolutionResult.rootComponent }
                            .map(::componentCoordinates),
                    )
                    forbiddenGroupPrefixes.set(if (flavor == "oss") OSS_FORBIDDEN_GROUP_PREFIXES else emptyList())
                    forbiddenProjects.set(if (flavor == "play") ACQUISITION_PROJECTS else emptyList())
                    requiredGroupPrefixes.set(if (flavor == "full") FULL_REQUIRED_GROUP_PREFIXES else emptyList())
                    requiredProjects.set(if (flavor == "full") ACQUISITION_PROJECTS else emptyList())
                    report.set(layout.buildDirectory.file("reports/distribution/$variant.txt"))
                }
            }
        }
    tasks.register("checkDistributionClasspaths") {
        description =
            "Every distribution classpath gate: no GMS/Firebase in oss, no acquisition module in play, both in full."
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

private val FULL_REQUIRED_GROUP_PREFIXES = listOf("com.google.android.gms")

/** The acquisition modules (M15 waves 4–5); each must exist, since `full` requires it. */
private val ACQUISITION_PROJECTS = listOf(":feature:discover")
