import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

/**
 * Builds a Rust cdylib with `cargo ndk` and writes `<abi>/lib<name>.so` into [outputDir],
 * ready to be registered as a generated jniLibs directory.
 */
@CacheableTask
abstract class CargoNdkTask : DefaultTask() {
    /** Every file whose change must rebuild the library. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** The cargo workspace. Cargo must run from here to pick up `.cargo/config.toml`. */
    @get:Internal
    abstract val workspaceDir: DirectoryProperty

    @get:Input
    abstract val crateName: Property<String>

    /** A cargo profile name; `release` maps to `--release`. */
    @get:Input
    abstract val cargoProfile: Property<String>

    @get:Input
    abstract val abis: ListProperty<String>

    /** The platform API level passed to cargo-ndk (`-P`). */
    @get:Input
    abstract val apiLevel: Property<Int>

    /** Tracked by version rather than path, so the cache entry is machine-independent. */
    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val ndkDirectory: DirectoryProperty

    /** `rustc -vV` output: a toolchain update changes the library without touching sources. */
    @get:Input
    abstract val rustcVersion: Property<String>

    /**
     * Directory holding `cargo` and the rustup proxies. An IDE-started Gradle daemon often
     * lacks it on PATH.
     */
    @get:Internal
    abstract val cargoBinDir: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @get:Inject
    abstract val fileSystemOperations: FileSystemOperations

    @TaskAction
    fun build() {
        val out = outputDir.get().asFile
        // cargo-ndk only adds files, so clear out libraries from removed ABIs or crates.
        fileSystemOperations.delete { delete(out) }
        out.mkdirs()

        val args = buildList {
            add("ndk")
            abis.get().forEach { add("-t"); add(it) }
            add("-P"); add(apiLevel.get().toString())
            add("-o"); add(out.absolutePath)
            add("build")
            add("-p"); add(crateName.get())
            val profile = cargoProfile.get()
            if (profile == "release") add("--release") else { add("--profile"); add(profile) }
        }
        val binDir = cargoBinDir.get()
        execOperations.exec {
            workingDir = workspaceDir.get().asFile
            executable = java.io.File(binDir, "cargo").takeIf { it.exists() }?.path ?: "cargo"
            args(args)
            environment("ANDROID_NDK_HOME", ndkDirectory.get().asFile.absolutePath)
            environment("PATH", binDir + java.io.File.pathSeparator + System.getenv("PATH").orEmpty())
            // Either variable replaces the target rustflags in native/.cargo/config.toml,
            // which would drop the 16 KB page alignment.
            environment.remove("RUSTFLAGS")
            environment.remove("CARGO_ENCODED_RUSTFLAGS")
        }
    }
}
