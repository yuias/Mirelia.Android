import java.util.Properties
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// Shown in Settings next to the version. "unknown" when the build does not run in a git checkout.
val gitHash = providers.exec {
    commandLine("git", "rev-parse", "--short", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim().ifEmpty { "unknown" } }

// Release signing, from keystore.properties at the repository root (git-ignored) or from
// environment variables. A value in the file wins. Without a store file the release build is
// left unsigned instead of failing, so builds without the key still work.
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? =
    (keystoreProps.getProperty(key) ?: providers.environmentVariable(env).orNull)?.takeIf { it.isNotBlank() }
val releaseStoreFile = signingValue("storeFile", "MIRELIA_KEYSTORE_FILE")

android {
    namespace = "app.rly3h.mirelia"
    compileSdk = 37
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "app.rly3h.mirelia"
        minSdk = 36
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "GIT_HASH", "\"${gitHash.get()}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile)
                storePassword = signingValue("storePassword", "MIRELIA_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "MIRELIA_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "MIRELIA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // The two builds are signed with different keys, so a separate id lets them be installed side by side.
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin { jvmToolchain(21) }

// The exported schema JSON is committed, so future migrations can be tested against it.
room { schemaDirectory("$projectDir/schemas") }

val nativeWorkspace = rootProject.layout.projectDirectory.dir("native")
val cargoBin = providers.environmentVariable("CARGO_HOME")
    .orElse(providers.systemProperty("user.home").map { "$it/.cargo" })
    .map { "$it/bin" }
// Falls back to PATH for Rust installs outside rustup's default location.
val rustcVersionOutput = providers.exec {
    val rustc = file("${cargoBin.get()}/rustc")
    commandLine(if (rustc.exists()) rustc.path else "rustc", "-vV")
}.standardOutput.asText
androidComponents {
    onVariants { variant ->
        // An unsigned release keeps a distinct name so it cannot be mistaken for an installable build.
        val apkName = when {
            variant.buildType == "debug" -> "mirelia.debug.apk"
            releaseStoreFile != null -> "mirelia.apk"
            else -> "mirelia-unsigned.apk"
        }
        variant.outputs.forEach { it.outputFileName.set(apkName) }

        val cargoTask = tasks.register<CargoNdkTask>(
            "cargoNdk${variant.name.replaceFirstChar { it.uppercase() }}",
        ) {
            workspaceDir.set(nativeWorkspace)
            sources.from(
                fileTree(nativeWorkspace) {
                    include(
                        "**/*.rs",
                        "crates/**/*.cpp",
                        "crates/**/*.h",
                        "third_party/**/*.h",
                        "third_party/**/*.inc",
                        "**/Cargo.toml",
                        "Cargo.lock",
                        ".cargo/config.toml",
                        "rust-toolchain.toml",
                    )
                    exclude("target/**")
                },
            )
            crateName.set("mirelia-android")
            cargoProfile.set(if (variant.buildType == "release") "release" else "android-dev")
            abis.set(listOf("arm64-v8a", "x86_64"))
            // The highest platform level NDK 27 ships; must not exceed minSdk.
            apiLevel.set(35)
            ndkVersion.set(android.ndkVersion)
            ndkDirectory.set(androidComponents.sdkComponents.ndkDirectory)
            cargoBinDir.set(cargoBin)
            rustcVersion.set(rustcVersionOutput)
            outputDir.set(layout.buildDirectory.dir("generated/cargoNdk/${variant.name}"))
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargoTask, CargoNdkTask::outputDir)

        val licenseTask = tasks.register<LicenseAssetsTask>(
            "licenseAssets${variant.name.replaceFirstChar { it.uppercase() }}",
        ) {
            workspaceDir.set(nativeWorkspace)
            cargoManifests.from(
                fileTree(nativeWorkspace) {
                    include("Cargo.lock", "Cargo.toml", "crates/*/Cargo.toml")
                },
            )
            crateName.set("mirelia-android")
            targets.set(listOf("aarch64-linux-android", "x86_64-linux-android"))
            ownSourcePrefix.set("git+https://github.com/yuias/Mirelia?")
            cargoBinDir.set(cargoBin)
            jvmModules.set(
                variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map { root ->
                    val seen = mutableSetOf<ResolvedComponentResult>()
                    val queue = ArrayDeque(listOf(root))
                    while (queue.isNotEmpty()) {
                        val component = queue.removeFirst()
                        if (!seen.add(component)) continue
                        component.dependencies.filterIsInstance<ResolvedDependencyResult>().mapTo(queue) { it.selected }
                    }
                    seen.mapNotNull { it.id as? ModuleComponentIdentifier }.map { "${it.group}:${it.module}" }.toSortedSet()
                },
            )
            // From the license element of each module's POM.
            apacheGroups.set(
                listOf(
                    "androidx",
                    "com.google.accompanist",
                    "com.google.code.findbugs",
                    "com.google.errorprone",
                    "com.google.guava",
                    "com.google.j2objc",
                    "com.squareup.okio",
                    "io.coil-kt.coil3",
                    "org.jetbrains",
                    "org.jspecify",
                ),
            )
            apacheText.set(layout.projectDirectory.file("licenses/apache-2.0.txt"))
            otherModules.set(
                mapOf(
                    "androidx.datastore:datastore-preferences-external-protobuf" to "licenses/datastore-protobuf.txt",
                    "org.checkerframework:checker-qual" to "licenses/checker-qual.txt",
                ),
            )
            extraNotices.set(
                mapOf(
                    "r8brain-free-src" to "r8brain-free-src/LICENSE",
                    "Ooura FFT" to "licenses/ooura-fft.txt",
                ),
            )
            noticeFiles.from(
                fileTree("licenses"),
                nativeWorkspace.file("third_party/r8brain-free-src/LICENSE"),
            )
            outputDir.set(layout.buildDirectory.dir("generated/licenseAssets/${variant.name}"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(licenseTask, LicenseAssetsTask::outputDir)
    }
}

// Robolectric downloads its android-all jar from Maven Central into ~/.m2 at test time.
// Resolving it through Gradle instead keeps it in the Gradle cache and lets tests run
// offline.
val robolectricRuntime = configurations.create("robolectricRuntime")
val robolectricRuntimeDir = layout.buildDirectory.dir("robolectric-runtime")
val copyRobolectricRuntime = tasks.register<Sync>("copyRobolectricRuntime") {
    from(robolectricRuntime)
    into(robolectricRuntimeDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(copyRobolectricRuntime)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricRuntimeDir.get().asFile.absolutePath)
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.viewmodel.navigation3)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.media3.common)
    implementation(libs.media3.session)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.coil.compose)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.espresso.core)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    robolectricRuntime(libs.robolectric.android.all)
}
