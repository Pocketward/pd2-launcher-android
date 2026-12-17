import java.util.Properties
import javax.inject.Inject
import org.gradle.process.CommandLineArgumentProvider
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

@CacheableTask
abstract class GenerateNativeShellAssets @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val prepareScript: RegularFileProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val cliArchive: RegularFileProperty

    @get:Internal
    abstract val cliCache: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        exec.exec {
            environment("PD2_NSH_CLI_CACHE", cliCache.get().asFile.path)
            environment("PD2_NSH_CLI_ARCHIVE", cliArchive.orNull?.asFile?.path.orEmpty())
            commandLine("bash", prepareScript.get().asFile.path, outputDirectory.get().asFile.path)
        }
    }
}

val nativeShellCache = gradle.gradleUserHomeDir.resolve("native-shell")
val nativeShellCliCache = nativeShellCache.resolve("cli")
val nativeShellCliArchive = providers.environmentVariable("PD2_NSH_CLI_ARCHIVE").filter { it.isNotEmpty() }.map(::File)
val nativeShellBuildScript = rootProject.file("../shared/nsh/build-ui.sh")
val generateNativeShellAssets = tasks.register<GenerateNativeShellAssets>("generateNativeShellAssets") {
    sources.from(rootProject.fileTree("../shared/launcher-ui") { exclude(".nsh/**", "tests/**", "**/*.md") }, nativeShellBuildScript)
    prepareScript.set(rootProject.file("nsh/prepare-assets.sh"))
    cliArchive.fileProvider(nativeShellCliArchive)
    cliCache.set(nativeShellCliCache)
    outputDirectory.set(layout.buildDirectory.dir("generated/nativeShellAssets"))
}

val nativeShellTests = rootProject.file("../shared/launcher-ui/tests")
val testNativeShellUi = tasks.register<Exec>("testNativeShellUi") {
    group = "verification"
    description = "Run the Native Shell launcher UI tests."
    onlyIf("the Native Shell UI tests are present") { nativeShellTests.isDirectory }
    environment("PD2_NSH_CLI_CACHE", nativeShellCliCache.path)
    environment("PD2_NSH_CLI_ARCHIVE", nativeShellCliArchive.orNull?.path.orEmpty())
    commandLine("bash", nativeShellBuildScript.path, "--test")
}
tasks.named("check") { dependsOn(testNativeShellUi) }

val nativeShellAarScript = rootProject.file("nsh/prepare-aar.sh")
val nativeShellTextPatch = rootProject.file("nsh/TextLayouts.patch")
val nativeShellRipplePatch = rootProject.file("nsh/Ripple.patch")
val nativeShellAar = layout.buildDirectory.file("native-shell/nsh.aar")
val nativeShellArchive = providers.environmentVariable("PD2_NSH_ANDROID_ARCHIVE").filter { it.isNotEmpty() }.map(::File).orNull
val nativeShellTextSource = providers.environmentVariable("PD2_NSH_TEXT_LAYOUTS_SOURCE").filter { it.isNotEmpty() }.map(::File).orNull
val nativeShellRippleSource = providers.environmentVariable("PD2_NSH_RIPPLE_SOURCE").filter { it.isNotEmpty() }.map(::File).orNull
val nativeShellAndroidJar = providers.provider {
    androidComponents.sdkComponents.bootClasspath.get().single { it.asFile.name == "android.jar" }.asFile
}
val prepareNativeShellAar = tasks.register<Exec>("prepareNativeShellAar") {
    inputs.files(nativeShellAarScript, nativeShellTextPatch, nativeShellRipplePatch, nativeShellAndroidJar).withPathSensitivity(PathSensitivity.NONE)
    inputs.property("jdk", "${System.getProperty("java.vendor")} ${System.getProperty("java.runtime.version")}")
    nativeShellArchive?.let { inputs.file(it).withPathSensitivity(PathSensitivity.NONE) }
    nativeShellTextSource?.let { inputs.file(it).withPathSensitivity(PathSensitivity.NONE) }
    nativeShellRippleSource?.let { inputs.file(it).withPathSensitivity(PathSensitivity.NONE) }
    outputs.file(nativeShellAar)
    environment("PD2_NSH_TEXT_LAYOUTS_SOURCE", nativeShellTextSource?.path.orEmpty())
    environment("PD2_NSH_RIPPLE_SOURCE", nativeShellRippleSource?.path.orEmpty())
    environment("PD2_NSH_OFFLINE", gradle.startParameter.isOffline.toString())
    commandLine(
        "bash", nativeShellAarScript.path, nativeShellAar.get().asFile.path,
        nativeShellCache.resolve("android").path, nativeShellArchive?.path.orEmpty(),
    )
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(nativeShellAndroidJar.get().path, System.getProperty("java.home"))
    })
}

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(generateNativeShellAssets, GenerateNativeShellAssets::outputDirectory)
}

/**
 * The versionCode of a Stable's name MAJOR.MINOR.PATCH: ((MAJOR * 100 + MINOR) * 100 + PATCH) * 100
 * + 99, so every later Stable has a higher code: 0.3.8 is 30899.
 */
fun stableCodeOf(name: String): Int {
    val match = Regex("""(\d+)\.(\d{1,2})\.(\d{1,2})""").matchEntire(name)
        ?: error("$name is not MAJOR.MINOR.PATCH")
    val (major, minor, patch) = match.destructured.toList().map { it.toInt() }
    return ((major * 100 + minor) * 100 + patch) * 100 + 99
}

/**
 * The versionCode of a versionName: a Stable's own ([stableCodeOf]), and for MAJOR.MINOR.PATCH-beta.N
 * the code of the Stable it was made after, [betaBase], which a beta must name and a Stable must
 * not. So a beta and its Stable replace each other in place: Android refuses only a lower code.
 * The name still orders the betas of one Stable: 0.4.0-beta.2 comes after 0.4.0-beta.1.
 */
fun versionCodeOf(name: String, betaBase: String?): Int {
    val beta = Regex("""(\d+\.\d{1,2}\.\d{1,2})-beta\.([1-9]|[1-8]\d|9[0-8])""").matchEntire(name)
    if (beta == null) {
        check(betaBase == null) { "versionName $name is a Stable, so betaBase must be null, not $betaBase" }
        return stableCodeOf(name)
    }
    checkNotNull(betaBase) { "versionName $name is a beta, so betaBase must name the Stable it was made after" }
    val base = stableCodeOf(betaBase)
    check(base < stableCodeOf(beta.groupValues[1])) { "betaBase $betaBase is not older than the beta $name" }
    return base
}

// This file has no unit tests, so each build checks versionCodeOf's rules.
check(versionCodeOf("0.3.8", null) == 30899 && versionCodeOf("0.4.0-beta.2", "0.3.8") == 30899) { "versionCodeOf gives wrong codes" }
listOf(
    "0.3.8" to "0.3.7", "0.4.0-beta.1" to null, "0.4.0-beta.1" to "0.4.0", "0.4.0-beta.1" to "0.4.1",
    "0.4.0-beta1" to "0.3.8", "0.4.0-beta.99" to "0.3.8",
).forEach { (name, base) ->
    check(runCatching { versionCodeOf(name, base) }.isFailure) { "versionCodeOf takes $name with betaBase $base" }
}

// A test build (build.sh: PD2_TEST_BUILD=<label>): `-Ppd2.testBuild=<label>`, the issue and
// the number of its test build (37v2), or "ci", shows the version as
// "<versionName> (test <label>)" in About and device.txt (SHOWN_VERSION); the versionName and
// versionCode stay the version's own, which the updater reads. `-Ppd2.testCommit=<commit>` names
// the commit it was built from in device.txt.
val testBuild: String? = providers.gradleProperty("pd2.testBuild").orNull?.also {
    require(Regex("[1-9][0-9]{0,7}v[1-9][0-9]{0,2}|ci").matches(it)) { "pd2.testBuild $it is not <issue>v<N> or ci" }
}
val testCommit: String = providers.gradleProperty("pd2.testCommit").orNull.orEmpty().also {
    require(it.isEmpty() || Regex("[0-9a-f]{40}(-dirty)?").matches(it)) { "pd2.testCommit $it is not a commit" }
}

// Release signing (docs/BUILDING.md): the key stays outside the repository.
// `build.sh release` mounts ~/.config/pd2launcher and names its
// release-signing.properties (storeFile, relative to it; storePassword; keyAlias; keyPassword)
// in PD2_RELEASE_SIGNING.
val releaseSigning: File? = System.getenv("PD2_RELEASE_SIGNING")?.let(::File)?.takeIf { it.isFile }

// The runtime parts the build packs, as their pins name them (runtime/config.sh, userland/config.sh,
// the Box64 patches), for device.txt: "unknown" where a pin is missing.
fun pinned(file: String, name: String): String =
    rootProject.file(file).takeIf { it.isFile }?.readLines()
        ?.firstNotNullOfOrNull { line -> line.trim().takeIf { it.startsWith("$name=") }?.substringAfter('=')?.trim('"') }
        ?: "unknown"
val box64Patches: String = rootProject.file("runtime/patches/box64").list()
    ?.filter { it.endsWith(".patch") }?.map { it.take(4) }?.sorted()?.joinToString(" ")
    ?: "none"
val runtimeParts = "Wine ${pinned("runtime/config.sh", "WINE_VERSION")}, " +
    "Box64 ${pinned("runtime/config.sh", "BOX64_COMMIT").take(8)} with patches $box64Patches, " +
    "Mesa ${pinned("userland/config.sh", "MESA_VERSION")} ${pinned("userland/config.sh", "MESA_COMMIT").take(8)}"

android {
    namespace = "com.pd2launcher.app"
    // compileSdk may be higher than targetSdk; targetSdk is 28 because Android lets an app run
    // programs from its own folder only up to target 28.
    compileSdk = 36
    buildToolsVersion = "36.0.0" // as installed in the build image
    ndkVersion = "27.2.12479018" // r27c, installed in the build image

    defaultConfig {
        applicationId = "com.pd2launcher.app"
        // Android 11: our glibc answers the system calls its app seccomp policy blocks, which are
        // all those that Android 12 and 13 block too (userland/glibc/README.md). Calls of a later
        // API check the SDK first; NDK functions above API 30 are weak references
        // (src/main/cpp/CMakeLists.txt). Above targetSdk, which the plugin warns about but builds.
        minSdk = 30
        targetSdk = 28
        // arm64 only: the App runs the ARM64 engine, so a 32-bit-only phone gets Android's own
        // "not compatible" refusal at install. abiFilters limits our own CMake libraries and the
        // libraries inside dependencies (zstd-jni, androidx.graphics.path) alike.
        ndk { abiFilters += "arm64-v8a" }
        versionName = "0.4.2"
        // A beta build names here the Stable it was made after ("0.3.8" for 0.4.0-beta.1 after 0.3.8),
        // and takes its versionCode; a Stable leaves it null ([versionCodeOf]).
        val betaBase: String? = null
        versionCode = versionCodeOf(versionName!!, betaBase)
        buildConfigField("String", "SHOWN_VERSION", "\"$versionName${testBuild?.let { " (test $it)" }.orEmpty()}\"")
        buildConfigField("String", "TEST_COMMIT", "\"$testCommit\"")
        // App updates (AppUpdater): the public releases the app reads (the newest 30, so that betas
        // cannot hide a Stable), where their files must be, the name its APKs have there (the release
        // workflow's), and the SHA-256 of the certificate they are signed with (the release workflow's
        // key). A debug build looks only at a test feed, whose files may be anywhere, and takes its own
        // certificate.
        buildConfigField("String", "UPDATE_FEED", "\"https://api.github.com/repos/Pocketward/pd2-launcher-android/releases?per_page=30\"")
        buildConfigField("String", "UPDATE_RELEASES", "\"https://github.com/Pocketward/pd2-launcher-android/releases/\"")
        buildConfigField("String", "UPDATE_APK_PREFIX", "\"pd2-launcher-android-\"")
        buildConfigField("String", "UPDATE_CERTIFICATE", "\"90b7d9adf3f0c2c1bac5351f8cc972c9f984704c181f03f8cc206d2711a2972d\"")
        buildConfigField("String", "RUNTIME_PARTS", "\"$runtimeParts\"")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        if (releaseSigning != null) {
            val properties = Properties().apply { releaseSigning.inputStream().use { load(it) } }
            create("release") {
                storeFile = File(releaseSigning.parentFile, properties.getProperty("storeFile"))
                storePassword = properties.getProperty("storePassword")
                keyAlias = properties.getProperty("keyAlias")
                keyPassword = properties.getProperty("keyPassword")
            }
        }
    }
    // The debug build type is the development build: its own application id, so it installs
    // beside the release app, and its own name and launcher mark (src/debug/res). Both carry the
    // same App userland, which each rewrites for its own data folder as it unpacks it.
    // This line's development build (0.3) is com.pd2launcher.app.dev3, "PD2 Launcher Dev 0.3", so
    // it also installs beside the 0.2 line's development build (com.pd2launcher.app.dev). With the
    // Gradle property pd2.asFexDev=true (build.sh: PD2_DEV_AS_FEX_DEV=1) it builds as
    // com.pd2launcher.app.dev, "PD2 Launcher Dev", to install over that build: an update in place
    // from it (docs/BUILDING.md).
    val asFexDev = providers.gradleProperty("pd2.asFexDev").map { it.toBoolean() }.getOrElse(false)
    val devName = if (asFexDev) "PD2 Launcher Dev" else "PD2 Launcher Dev 0.3"
    // R8 (code shrinking) for the release build: Android keeps the app's dex code in memory, and
    // R8 removes the code that the app does not call. proguard-rules.pro keeps the names of
    // classes and methods (readable stack traces in shared logs) and the code that native code
    // finds by name. With the Gradle property pd2.devR8=true (build.sh: PD2_DEV_R8=1) the debug
    // build also goes through R8, for device tests of the shrunk code; for a debuggable build R8
    // only removes code and does not optimize it.
    val devR8 = providers.gradleProperty("pd2.devR8").map { it.toBoolean() }.getOrElse(false)
    buildTypes {
        getByName("debug") {
            applicationIdSuffix = if (asFexDev) ".dev" else ".dev3"
            resValue("string", "app_name", devName)
            resValue("string", "files_root_title", devName)
            if (devR8) {
                isMinifyEnabled = true
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            }
        }
        getByName("release") {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1" // as installed in the build image
        }
    }

    // The Launcher engine: the standalone ARM64 Launcher (engine/build.sh),
    // staged by build.sh as engine/arm64-v8a/libpd2launcher.so (gitignored). As a native
    // library it is extracted executable into nativeLibraryDir and replaced with each App update;
    // the session service starts it through the App userland's loader.
    sourceSets["main"].jniLibs.srcDir("engine")

    // The system-driver mode's parts (the game on the phone's own Vulkan driver, for GPUs that the
    // built-in drivers do not support): the App userland's part (userland/pack.sh:
    // system-driver/assets/userland-system-driver/) and virglrenderer's servers (devdriver/build.sh,
    // staged by build.sh as system-driver/jniLibs/arm64-v8a/libvirgl_*.so), both gitignored. With
    // the Gradle property pd2.systemDriver=false (build.sh: PD2_SYSTEM_DRIVER=0) the APK leaves both
    // out, and the app has no route to the phone's own driver (DriverChoice, UserlandAssets).
    val systemDriver = providers.gradleProperty("pd2.systemDriver").map {
        when (it) {
            "true" -> true
            "false" -> false
            else -> throw GradleException("pd2.systemDriver is true or false, not '$it'")
        }
    }.getOrElse(true)
    if (systemDriver) {
        sourceSets["main"].assets.srcDir("system-driver/assets")
        sourceSets["main"].jniLibs.srcDir("system-driver/jniLibs")
    }

    packaging {
        jniLibs {
            // Extract native libraries at install, so the engine exists as a file to run.
            useLegacyPackaging = true
            // Ship the engine and the system-driver mode's vtest server (android/devdriver/build.sh)
            // byte-identical to the built artifacts (they are already stripped).
            keepDebugSymbols += "**/libpd2launcher.so"
            keepDebugSymbols += "**/libvirgl_*.so"
        }
    }

    androidResources {
        // The App userland archives (userland/pack.sh: the main one and its parts) are already
        // zstd-compressed and are streamed from the APK; storing them uncompressed avoids a second
        // inflate.
        noCompress += "zst"
    }

    lint {
        // targetSdk 28 is deliberate; the lint checks for old targets do not apply.
        disable += "ExpiredTargetSdkVersion"
        disable += "OldTargetApi"
        // A call of an API that Android has only above minSdk (Path.of is API 34, the app's
        // minSdk is 30) crashes there with NoSuchMethodError. NewApi is an error, not fatal, so the
        // release lint check (lintVitalRelease, which build.sh check and release run) skipped it;
        // fatal, it stops the check. The same for a class, method or field of a newer API used
        // without a version check (InlinedApi for constants stays a warning).
        fatal += "NewApi"
    }
}

// A release build is never left unsigned (the plugin would make app-release-unsigned.apk).
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        if (releaseSigning == null) {
            throw GradleException(
                "release signing is missing: PD2_RELEASE_SIGNING must name the release-signing.properties " +
                    "of the release key (build.sh release; docs/BUILDING.md)",
            )
        }
    }
}

// The Game view's native rules, checked by host programs before the JVM tests: the app's clock and
// the direct present's newest frame (src/main/cpp/frame_pacing.c, by
// src/test/cpp/frame_pacing_test.c, with Mesa patch 0008's rule written out), and its copy layer's
// buffers (src/main/cpp/frame_layer.cpp and the copy that uses it, frame_copy.c) and the direct
// present's newest frame (src/main/cpp/present_server.cpp), against stub Android APIs, by
// src/test/cpp/frame_layer_test.cpp; the pattern of the direct present's linear-layout proof
// (src/main/cpp/linear_layout.h, by src/test/cpp/linear_layout_test.c); the frame split (src/main/cpp/frame_split.c, by
// src/test/cpp/frame_split_test.c); Detailed logging's pointer split (src/main/cpp/pointer_split.c,
// by src/test/cpp/pointer_split_test.c, with Mesa patch 0008's ring writer written out); and the
// game's sound path: the ring between Wine's ALSA plugin
// and the app (../runtime/pd2-audio/pd2_audio_ring.h) and the resampler
// (src/main/cpp/game_audio_resampler.c, by src/test/cpp/game_audio_test.c); x-input-relay's log
// counts (../userland/x-input-relay-counts.h, by src/test/cpp/relay_counts_test.c); and the libhybris
// route's wait for the app's clock and its present queue (../userland/hybris/present_counter.h and
// present_queue.h, by src/test/cpp/hybris_clock_test.c, on a real page and futex, with real
// threads). The NDK's clang builds each as a
// static x86_64 program, which the build image (linux/amd64) runs. Skipped where a test, the NDK's
// Linux x86_64 clang or a Linux x86_64 host to run the program is not.
val nativeHostTestPrograms = mapOf(
    "frame_pacing_test" to listOf("src/test/cpp/frame_pacing_test.c", "src/main/cpp/frame_pacing.c"),
    "frame_layer_test" to listOf(
        "src/test/cpp/frame_layer_test.cpp", "src/test/cpp/frame_copy_harness.c", "src/main/cpp/frame_layer.cpp",
        "src/main/cpp/frame_pacing.c", "src/main/cpp/pointer_split.c", "src/main/cpp/frame_split.c", "src/test/cpp/present_server_harness.cpp",
        "src/main/cpp/buffer_layout.cpp",
    ),
    "linear_layout_test" to listOf("src/test/cpp/linear_layout_test.c"),
    "pointer_split_test" to listOf("src/test/cpp/pointer_split_test.c", "src/main/cpp/pointer_split.c"),
    "frame_split_test" to listOf("src/test/cpp/frame_split_test.c", "src/main/cpp/frame_split.c"),
    "game_audio_test" to listOf("src/test/cpp/game_audio_test.c", "src/main/cpp/game_audio_resampler.c"),
    "hybris_clock_test" to listOf("src/test/cpp/hybris_clock_test.c"),
    "venus_host_memory_test" to listOf("src/test/cpp/venus_host_memory_test.c"),
    "relay_counts_test" to listOf("src/test/cpp/relay_counts_test.c"),
)
// Read only when a host-test task is configured: not on every Gradle run.
val nativeHostClang by lazy { android.ndkDirectory.resolve("toolchains/llvm/prebuilt/linux-x86_64/bin/clang") }
val nativeHostIsLinuxX64 = System.getProperty("os.name") == "Linux" && System.getProperty("os.arch") in setOf("amd64", "x86_64")
val nativeHostTests by tasks.registering
for ((name, paths) in nativeHostTestPrograms) {
    val sources = paths.map { file(it) }
    val program = layout.buildDirectory.file("native-host-tests/$name").get().asFile
    val build = tasks.register<Exec>("build_$name") {
        onlyIf { sources[0].isFile && nativeHostClang.canExecute() && nativeHostIsLinuxX64 }
        // With every header and C file they read: frame_copy_harness.c includes frame_copy.c, and
        // hybris_clock_test.c includes ../userland/hybris/present_counter.h and present_queue.h.
        inputs.files(
            sources + fileTree("src/main/cpp") + fileTree("../runtime/pd2-audio") + fileTree("../userland/hybris") +
                fileTree("../userland") { include("*.h") },
        )
        outputs.file(program)
        doFirst { program.parentFile.mkdirs() }
        commandLine(
            listOf(
                nativeHostClang.path,
                "--target=x86_64-linux-android33", "-static", "-O2", "-Wall", "-Wextra", "-Werror",
                "-fno-exceptions", "-fno-rtti", "-I", file("src/main/cpp").path,
                "-I", file("../runtime/pd2-audio").path, "-I", file("../userland").path, "-o", program.path,
            ) + sources.map { it.path } + "-lm",
        )
    }
    val run = tasks.register<Exec>("run_$name") {
        dependsOn(build)
        onlyIf { sources[0].isFile && nativeHostClang.canExecute() && nativeHostIsLinuxX64 }
        commandLine(program.path)
    }
    nativeHostTests { dependsOn(run) }
}
tasks.matching { it.name == "testDebugUnitTest" }.configureEach { dependsOn(nativeHostTests) }

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(files(nativeShellAar).builtBy(prepareNativeShellAar))
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.core:core-ktx:1.16.0")
    // Control channel: JSON messages and the snapshot StateFlow.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    // App userland unpack: streaming zstd decompression of the archive asset. zstd-jni wraps the
    // reference C zstd (the same library pack.sh compresses with), ships arm64 builds in its AAR
    // and streams without loading the archive into memory. Pinned exactly: 1.5.7-12 is the newest
    // release whose AAR does not require compileSdk 37. The JVM unit tests use plain tar.
    implementation("com.github.luben:zstd-jni:1.5.7-12@aar")

    testImplementation("junit:junit:4.13.2")
}
