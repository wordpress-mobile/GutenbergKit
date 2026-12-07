import groovy.json.JsonOutput
import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/**
 * Writes what the published library imposes on a host app: every module on its
 * release runtime classpath at the version Gradle resolved, plus its SDK levels
 * and Java version. `bin/check-android-dependencies.js` compares the report with
 * WordPress-Android's declared versions.
 */
abstract class ReportRuntimeDependencies : DefaultTask() {
    /** `group:name:version` for each resolved external module. */
    @get:Input
    abstract val modules: ListProperty<String>

    /** `37`, or `37.1` with a minor API level. */
    @get:Input
    abstract val compileSdk: Property<String>

    @get:Input
    abstract val minSdk: Property<Int>

    @get:Input
    abstract val java: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun write() {
        val json = JsonOutput.toJson(
            mapOf(
                "modules" to modules.get(),
                "compileSdk" to compileSdk.get(),
                "minSdk" to minSdk.get(),
                "java" to java.get(),
            )
        )
        report.get().asFile.writeText(JsonOutput.prettyPrint(json) + "\n")
    }

    companion object {
        /** Every external module reachable from [root], as `group:name:version`. */
        fun collectModules(root: ResolvedComponentResult): List<String> {
            val seen = mutableSetOf<ResolvedComponentResult>()
            val pending = ArrayDeque(listOf(root))
            while (pending.isNotEmpty()) {
                val component = pending.removeFirst()
                if (!seen.add(component)) continue
                component.dependencies
                    .filterIsInstance<ResolvedDependencyResult>()
                    .forEach { pending.add(it.selected) }
            }
            return seen
                .mapNotNull { it.id as? ModuleComponentIdentifier }
                .map { "${it.group}:${it.module}:${it.version}" }
                .sorted()
        }
    }
}
