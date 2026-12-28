import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

/**
 * Writes `licenses.json` into [outputDir], ready to be registered as a generated assets directory:
 * a list of `{names, text}`, one entry per distinct license text, covering the Rust crates linked
 * into the native library, the JVM modules on the runtime classpath and [extraNotices]. The app
 * shows it on its licenses page.
 *
 * A dependency whose license is not known to be covered fails the build, so that a new one cannot
 * ship without its notice.
 */
@CacheableTask
abstract class LicenseAssetsTask : DefaultTask() {
    /** The cargo workspace; tracked through [cargoManifests]. */
    @get:Internal
    abstract val workspaceDir: DirectoryProperty

    /** `Cargo.lock` and every `Cargo.toml`, which together decide the linked crates. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val cargoManifests: ConfigurableFileCollection

    @get:Input
    abstract val crateName: Property<String>

    /** The Rust target triples the app ships. */
    @get:Input
    abstract val targets: ListProperty<String>

    /** Start of the Cargo.lock source of crates from the project's own repository, which need no notice. */
    @get:Input
    abstract val ownSourcePrefix: Property<String>

    @get:Internal
    abstract val cargoBinDir: Property<String>

    /** `group:module` of every external module on the runtime classpath. */
    @get:Input
    abstract val jvmModules: SetProperty<String>

    /** Module groups under Apache-2.0; a group also covers the groups nested in it. */
    @get:Input
    abstract val apacheGroups: ListProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apacheText: RegularFileProperty

    /** `group:module` to the name of its text in [noticeFiles], for modules not under Apache-2.0. */
    @get:Input
    abstract val otherModules: MapProperty<String, String>

    /** Component name to the name of its text in [noticeFiles], for code in neither package manager. */
    @get:Input
    abstract val extraNotices: MapProperty<String, String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val noticeFiles: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun write() {
        val namesByText = mutableMapOf<String, MutableSet<String>>()
        fun add(name: String, text: String) {
            // Copies of one license differ in line endings and surrounding blank lines.
            namesByText.getOrPut(text.replace("\r\n", "\n").trim()) { sortedSetOf(String.CASE_INSENSITIVE_ORDER) } += name
        }
        val apache = apacheText.get().asFile.readText()
        fun notice(file: String) = noticeFiles.files.single { it.path.replace('\\', '/').endsWith("/$file") }.readText()

        extraNotices.get().forEach { (name, file) -> add(name, notice(file)) }
        // Linked into the native library but not a crate in Cargo.lock. MIT OR Apache-2.0.
        add("Rust standard library", apache)

        for (module in jvmModules.get()) {
            val group = module.substringBefore(':')
            val other = otherModules.get()[module]
            when {
                other != null -> add(module, notice(other))
                apacheGroups.get().any { group == it || group.startsWith("$it.") } -> add(group, apache)
                else -> throw GradleException("Unknown license of $module: check it and add it to the license task in app/build.gradle.kts")
            }
        }

        for (crate in linkedCrates()) addCrate(crate, apache, ::add)

        val entries = namesByText.map { (text, names) -> mapOf("names" to names.toList(), "text" to text) }
            .sortedBy { (it.getValue("names") as List<*>).first().toString().lowercase() }
        // Everything left in the folder ships, including files an older version of this task wrote.
        val dir = outputDir.get().asFile
        dir.deleteRecursively()
        dir.mkdirs()
        dir.resolve("licenses.json").writeText(JsonOutput.toJson(entries))
    }

    private fun addCrate(crate: Map<*, *>, apache: String, add: (String, String) -> Unit) {
        val name = crate["name"] as String
        val label = "$name ${crate["version"]}"
        val license = crate["license"] as String?
        val source = crate["source"] as String?
        if (source == null || source.startsWith(ownSourcePrefix.get())) return
        val files = File(crate["manifest_path"] as String).parentFile.listFiles().orEmpty()
            .filter { it.name.startsWith("LICENSE", ignoreCase = true) }
        fun fail(): Nothing = throw GradleException("Cannot tell the license text of $label ($license): handle it in LicenseAssetsTask")

        // The parts of an AND all apply. encoding_rs is the only such crate so far.
        if (license == null || " AND " in license && name != "encoding_rs") fail()
        if (name == "encoding_rs") add(label, (files.find { it.name == "LICENSE-WHATWG" } ?: fail()).readText())
        // Apache-2.0 is taken wherever it is offered: its text names no copyright holder, so it also
        // serves the crates that are published without a license file.
        if ("Apache-2.0" in license) {
            add(label, apache)
            return
        }
        val text = (files.find { it.name == "LICENSE-MIT" } ?: files.singleOrNull() ?: fail()).readText()
        // MPL-2.0 section 3.2 requires telling recipients of the binary where the source is.
        val sourceNote = if (license == "MPL-2.0") "Source code: ${crate["repository"] ?: fail()} and https://crates.io\n\n" else ""
        add(label, sourceNote + text)
    }

    /** The `cargo metadata` packages compiled into the library; proc macros and build scripts are not. */
    private fun linkedCrates(): List<Map<*, *>> {
        val targetArgs = targets.get()
        val linked = targetArgs.flatMap { target ->
            cargo(
                "tree", "--locked", "-p", crateName.get(), "-e", "normal,no-proc-macro",
                "--target", target, "--prefix", "none", "-f", "{p}",
            ).lines().filter { it.isNotBlank() }.map { line -> line.split(' ').let { it[0] to it[1].removePrefix("v") } }
        }.toSet()
        val metadata = cargo(
            "metadata", "--locked", "--format-version", "1",
            *targetArgs.flatMap { listOf("--filter-platform", it) }.toTypedArray(),
        )
        val packages = ((JsonSlurper().parseText(metadata) as Map<*, *>)["packages"] as List<*>)
            .map { it as Map<*, *> }.associateBy { it["name"] to it["version"] }
        return linked.map { packages.getValue(it) }
    }

    private fun cargo(vararg arguments: String): String {
        val out = ByteArrayOutputStream()
        val binDir = cargoBinDir.get()
        execOperations.exec {
            workingDir = workspaceDir.get().asFile
            executable = File(binDir, "cargo").takeIf { it.exists() }?.path ?: "cargo"
            args(*arguments)
            environment("PATH", binDir + File.pathSeparator + System.getenv("PATH").orEmpty())
            standardOutput = out
        }
        return out.toString(Charsets.UTF_8)
    }
}
