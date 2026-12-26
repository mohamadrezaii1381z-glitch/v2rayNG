import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.jaredsburrows.license")
}

// The publisher's own server lists. The file is optional and ignored by Git, because the
// repository is public. The addresses still end up inside the APK, where anyone can read them.
val serverSlots = Regex("(home|explore|openvpn)\\.\\d+")
val builtInSources: String = run {
    val text = providers.fileContents(rootProject.layout.projectDirectory.file("hardvpn-servers.properties"))
        .asText.orNull ?: return@run ""
    val entries = Properties().apply { load(text.reader()) }
    val slots = entries.stringPropertyNames().map { it.substringBeforeLast('.') }.distinct().sorted()
    slots.joinToString("\n") { slot ->
        require(slot.matches(serverSlots)) { "hardvpn-servers.properties: unknown entry $slot" }
        val name = entries.getProperty("$slot.name")?.trim().orEmpty()
        val urls = entries.getProperty("$slot.url")?.trim().orEmpty().split(Regex("\\s+"))
        require(name.isNotEmpty() && '\t' !in name) { "hardvpn-servers.properties: $slot.name is missing" }
        require(urls.all { it.startsWith("https://") }) { "hardvpn-servers.properties: $slot.url must use https://" }
        "$slot\t$name\t${urls.joinToString(" ")}"
    }
}

fun javaString(value: String): String = value.toCharArray().joinToString("", "\"", "\"") { c ->
    when (c) {
        '"' -> "\\\""
        '\\' -> "\\\\"
        '\n' -> "\\n"
        in ' '..'~' -> c.toString()
        else -> "\\u%04x".format(c.code)
    }
}

// The report lists the Android libraries of a build; the notices the app shows are in
// src/main/assets/licenses and are updated from it by hand, see docs/LICENSES.md.
licenseReport {
    copyHtmlReportToAssets = false
}

android {
    // Code package only, never shown to users. The native libraries bind to its class names.
    namespace = "com.v2ray.ang"
    compileSdk = 37
    // Packaging strips the native libraries with this NDK. Without a match it silently ships
    // them with debug data, which holds the paths of the computer that built them.
    ndkVersion = "26.1.10909125"

    defaultConfig {
        // Permanent after the first Play upload. The shortcuts.xml files repeat it.
        applicationId = "net.hardvpn.app"
        minSdk = 24
        targetSdk = 37
        versionCode = 760
        versionName = "2.4.0"
        buildConfigField("String", "BUILT_IN_SOURCES", javaString(builtInSources))

        val abiFilterList = (properties["ABI_FILTERS"] as? String)?.split(';')
        splits {
            abi {
                isEnable = true
                reset()
                if (!abiFilterList.isNullOrEmpty()) {
                    include(*abiFilterList.toTypedArray())
                } else {
                    include(
                        "arm64-v8a",
                        "armeabi-v7a",
                        "x86_64",
                        "x86"
                    )
                }
                isUniversalApk = abiFilterList.isNullOrEmpty()
            }
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    flavorDimensions.add("distribution")
    productFlavors {
        // Installed from an APK file instead of the store.
        create("direct") {
            dimension = "distribution"
            applicationIdSuffix = ".direct"
            buildConfigField("String", "DISTRIBUTION", "\"Direct\"")
            buildConfigField("boolean", "TEST_SERVERS", project.hasProperty("testServers").toString())
        }
        create("playstore") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION", "\"Play Store\"")
            // Never configurable here: this flavor is the one that is published.
            buildConfigField("boolean", "TEST_SERVERS", "false")
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("libs")
        }
        // A copy of the public test list, for networks that block its site. Like TEST_SERVERS, it
        // never reaches a Play Store release.
        getByName("debug") { assets.srcDir("src/testServers/assets") }
        if (project.hasProperty("testServers")) {
            getByName("direct") { assets.srcDir("src/testServers/assets") }
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    applicationVariants.all {
        val variant = this
        val isDirect = variant.productFlavors.any { it.name == "direct" }
        if (isDirect) {
            val versionCodes =
                mapOf(
                    "armeabi-v7a" to 2, "arm64-v8a" to 1, "x86" to 4, "x86_64" to 3, "universal" to 0
                )

            variant.outputs
                .map { it as com.android.build.gradle.internal.api.ApkVariantOutputImpl }
                .forEach { output ->
                    val abi = output.getFilter("ABI") ?: "universal"
                    output.outputFileName = "HardVPN_${variant.versionName}-direct_${abi}.apk"
                    if (versionCodes.containsKey(abi)) {
                        output.versionCodeOverride =
                            (100 * variant.versionCode + versionCodes[abi]!!).plus(5000000)
                    } else {
                        return@forEach
                    }
                }
        } else {
            val versionCodes =
                mapOf("armeabi-v7a" to 4, "arm64-v8a" to 4, "x86" to 4, "x86_64" to 4, "universal" to 4)

            variant.outputs
                .map { it as com.android.build.gradle.internal.api.ApkVariantOutputImpl }
                .forEach { output ->
                    val abi = if (output.getFilter("ABI") != null)
                        output.getFilter("ABI")
                    else
                        "universal"

                    output.outputFileName = "HardVPN_${variant.versionName}_${abi}.apk"
                    if (versionCodes.containsKey(abi)) {
                        output.versionCodeOverride =
                            (1000000 * versionCodes[abi]!!).plus(variant.versionCode)
                    } else {
                        return@forEach
                    }
                }
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    androidResources {
        // Persian phones get Persian, all others English. See AppLocaleManager.
        localeFilters += listOf("en", "fa")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            // Treat Jupiter discovery warnings as failures: JUnit 4 failed on an invalid @Test
            // method, such as one that returns a value, while Jupiter only warns and skips it.
            // The key is @API(status = EXPERIMENTAL) in JUnit 6; after a JUnit upgrade, check
            // that a temporary `@Test fun probe() = 1` still fails the unit test task.
            it.systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
        }
    }

}

// --- Shared provisioning helpers (dependency tasks below) ---

/** Repository root: the :app project directory is <repo>/V2rayNG/app. */
val repoRootDir: File = layout.projectDirectory.asFile.parentFile.parentFile

/** Pinned NDK version (the AmneziaWG submodule's settings.gradle.kts pins the same). */
val pinnedNdkVersion = "26.1.10909125"

/**
 * `sdk.dir` from one local.properties file, when it names an existing
 * directory. Written by Android Studio at the *project root* (V2rayNG/),
 * not inside the :app module directory — looking only in the module
 * directory (an earlier behavior) missed it whenever the environment
 * variables were unset, which is the normal Android Studio case. The file
 * is parsed as a real properties file so its escaped
 * Windows paths (sdk.dir=C\:\\Users\\...) decode correctly.
 */
fun sdkDirFromLocalProperties(propsFile: File): String? {
    if (!propsFile.isFile) return null
    val decoded = try {
        val props = Properties()
        propsFile.inputStream().use { props.load(it) }
        props.getProperty("sdk.dir")?.trim()
    } catch (e: Exception) {
        null
    }
    if (!decoded.isNullOrBlank() && File(decoded).isDirectory) return decoded
    val raw = try {
        propsFile.readLines()
            .firstOrNull { it.trimStart().startsWith("sdk.dir=") }
            ?.substringAfter('=')?.trim()
    } catch (e: Exception) {
        null
    }
    if (!raw.isNullOrBlank() && File(raw).isDirectory) return raw
    return null
}

/**
 * Every candidate Android SDK root the build can learn about, most
 * authoritative first: `sdk.dir` from local.properties (module → project
 * root V2rayNG/ → repository root — the same files Android Studio writes
 * and AGP reads; AGP resolves sdk.dir BEFORE any environment variable),
 * then $ANDROID_HOME, $ANDROID_SDK_ROOT, then the per-OS default SDK
 * location. Duplicates are removed.
 *
 * NDK resolution consults EVERY candidate (see resolveNdkDir), not only
 * the first: the previous first-match-only resolution let a single stale
 * or wrong source — an environment variable shadowing local.properties,
 * or the default location guessing on a fresh clone where every
 * local.properties is gitignored and absent — hide an SDK that actually
 * contains the pinned NDK. That discovery defect, not the NDK validator,
 * was what made an installed NDK unreachable ("NDK installed but not
 * found"): with local.properties absent (fresh clone) and $ANDROID_HOME
 * unset, the resolver could never learn the real SDK path at all. The
 * buildHevJniLibs failure message prints this same list with each
 * candidate's NDK contents, so a future failure identifies its own source.
 */
fun sdkDirCandidates(): List<Pair<String, File>> {
    val seen = LinkedHashSet<String>()
    val out = mutableListOf<Pair<String, File>>()
    fun add(source: String, dir: File?) {
        if (dir != null && dir.isDirectory && seen.add(dir.absolutePath)) {
            out += source to dir
        }
    }
    val projectDir = layout.projectDirectory.asFile
    listOf(
        projectDir.resolve("local.properties"),
        projectDir.parentFile.resolve("local.properties"),
        repoRootDir.resolve("local.properties"),
    ).forEach { propsFile ->
        sdkDirFromLocalProperties(propsFile)?.let {
            add("sdk.dir in ${propsFile.absolutePath}", File(it))
        }
    }
    System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }
        ?.let { add("\$ANDROID_HOME", File(it)) }
    System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() }
        ?.let { add("\$ANDROID_SDK_ROOT", File(it)) }
    val home = System.getProperty("user.home").orEmpty()
    val os = System.getProperty("os.name").lowercase()
    val defaults = when {
        os.contains("win") -> listOfNotNull(
            System.getenv("LOCALAPPDATA")?.let { "$it/Android/Sdk" },
            "$home/AppData/Local/Android/Sdk",
        )
        os.contains("mac") -> listOf("$home/Library/Android/sdk")
        else -> listOf("$home/Android/Sdk", "$home/Android/sdk")
    }
    defaults.forEach { add("default SDK location", File(it)) }
    return out
}

/** The primary Android SDK directory — the first candidate, AGP's own order. */
fun resolveSdkDir(): File? = sdkDirCandidates().firstOrNull()?.second

/** A directory only counts as an NDK when it really contains the NDK tools. */
fun isValidNdkDir(dir: File): Boolean =
    dir.isDirectory &&
        (dir.resolve("source.properties").isFile ||
            dir.resolve("build/ndk-build").isFile ||
            dir.resolve("build/ndk-build.cmd").isFile ||
            dir.resolve("ndk-build.cmd").isFile)

/** Side-by-side NDK versions installed under <sdk>/ndk (for diagnostics). */
fun installedNdkVersions(sdk: File?): List<String> =
    sdk?.resolve("ndk")?.listFiles()
        ?.filter { it.isDirectory }?.map { it.name }?.sorted()
        .orEmpty()

/**
 * NDK directory for native builds, in priority order: the pinned
 * side-by-side NDK (<sdk>/ndk/26.1.10909125) whenever ANY candidate SDK
 * root contains it — so native builds receive exactly the pinned
 * toolchain even if the first SDK source is stale, points elsewhere, or
 * is missing — then a valid $NDK_HOME (an explicit user setting), then
 * the legacy <sdk>/ndk-bundle layout under any candidate. Any other
 * side-by-side version is deliberately NOT selected silently — the
 * pinned version is what the AmneziaWG submodule itself builds with, and
 * picking a different one would trade a clear error for an untested
 * toolchain. The version policy is unchanged from the single-source
 * implementation; only the set of SDK roots searched was widened, because
 * consulting just the first source could hide an installed pinned NDK.
 */
fun resolveNdkDir(): File? {
    val candidates = sdkDirCandidates()
    for ((_, sdk) in candidates) {
        val pinned = sdk.resolve("ndk").resolve(pinnedNdkVersion)
        if (isValidNdkDir(pinned)) return pinned
    }
    val env = System.getenv("NDK_HOME")
    if (!env.isNullOrBlank() && isValidNdkDir(File(env))) return File(env)
    for ((_, sdk) in candidates) {
        val legacy = sdk.resolve("ndk-bundle")
        if (isValidNdkDir(legacy)) return legacy
    }
    return null
}

/** The pinned side-by-side NDK under any candidate SDK root, when valid. */
fun resolvePinnedNdk(): File? = sdkDirCandidates().firstNotNullOfOrNull { (_, sdk) ->
    sdk.resolve("ndk").resolve(pinnedNdkVersion).takeIf { isValidNdkDir(it) }
}

/** sdkmanager inside a candidate SDK: bin/sdkmanager under any cmdline-tools subdirectory, or the legacy tools/bin. */
fun findSdkManager(sdk: File): File? {
    val isWin = System.getProperty("os.name").lowercase().contains("win")
    val names = if (isWin) listOf("sdkmanager.bat") else listOf("sdkmanager")
    // "latest" sorts before version numbers in descending order, so the
    // Studio-managed copy wins when several cmdline-tools are installed.
    val versionDirs = sdk.resolve("cmdline-tools").listFiles()
        ?.filter { it.isDirectory }
        ?.sortedByDescending { it.name }
        .orEmpty()
    for (dir in versionDirs) {
        for (name in names) {
            val candidate = dir.resolve("bin").resolve(name)
            if (candidate.isFile) return candidate
        }
    }
    for (name in names) {
        val legacy = sdk.resolve("tools").resolve("bin").resolve(name)
        if (legacy.isFile) return legacy
    }
    return null
}

/**
 * Extract every entry of an open ZipFile into destDir, refusing any entry
 * that would land outside destDir (zip-slip guard).
 */
fun extractZipEntries(zip: ZipFile, destDir: File) {
    destDir.mkdirs()
    val base = destDir.canonicalPath
    for (entry in zip.entries()) {
        val out = File(destDir, entry.name)
        val outPath = out.canonicalPath
        if (outPath != base && !outPath.startsWith(base + File.separator)) {
            throw GradleException("unexpected archive entry outside the target directory: ${entry.name}")
        }
        if (entry.isDirectory) {
            out.mkdirs()
            continue
        }
        out.parentFile.mkdirs()
        zip.getInputStream(entry).use { input ->
            out.outputStream().use { output -> input.copyTo(output) }
        }
    }
}

/**
 * The pinned Command-line Tools archive identity. Google's repository
 * manifest (https://dl.google.com/android/repository/repository2-3.xml,
 * remotePackage path="cmdline-tools", version 22.0, windows archive)
 * publishes exactly one checksum for this file — a SHA-1 — and no SHA-256
 * for it exists in any Google-published source (the manifest carries only
 * `checksum type="sha1"` entries and a `.sha256` sidecar does not exist),
 * so no SHA-256 is invented here. The pinned digest below is Google's own
 * manifest value for these exact bytes (size 155655386) — the same
 * integrity anchor Google's sdkmanager relies on for every package it
 * installs, including the pinned NDK later in this build.
 */
val pinnedCmdlineToolsZip = "commandlinetools-win-15859902_latest.zip"
val pinnedCmdlineToolsSha1 = "b9862337a13e2809a5159dc3a08d058091bd59f6"

/**
 * sdkmanager for a candidate SDK, bootstrapping the official Android SDK
 * Command-line Tools on Windows when the SDK has none: the archive comes
 * from Google's own repository, its SHA-1 is verified against Google's
 * published manifest digest before the ZIP is opened, and it must really
 * contain bin/sdkmanager.bat. Success is never claimed from the download
 * alone — installPinnedNdk re-verifies the NDK tools on disk afterwards.
 */
fun ensureSdkManager(sdk: File): File? {
    findSdkManager(sdk)?.let { return it }
    val isWin = System.getProperty("os.name").lowercase().contains("win")
    if (!isWin) return null
    val url = "https://dl.google.com/android/repository/$pinnedCmdlineToolsZip"
    val downloadDir = repoRootDir.resolve(".gradle/hardvpn")
    val zip = downloadDir.resolve("commandlinetools-win.zip")
    val extractDir = sdk.resolve(".hardvpn-cmdline-tmp")
    logger.lifecycle("Android SDK Command-line Tools not found under $sdk; downloading $url")
    try {
        downloadDir.mkdirs()
        zip.delete()
        extractDir.deleteRecursively()
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 30_000
        connection.readTimeout = 120_000
        connection.setRequestProperty("User-Agent", "HardVPN-Gradle")
        connection.inputStream.use { input ->
            zip.outputStream().use { output -> input.copyTo(output) }
        }
        if (zip.length() < 50_000_000) {
            throw GradleException("downloaded archive is only ${zip.length()} bytes")
        }
        // Cryptographic integrity check against Google's own manifest digest,
        // strictly before the archive is opened or extracted: a mismatch
        // deletes the file and aborts the bootstrap.
        val digest = MessageDigest.getInstance("SHA-1")
        zip.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actualSha1 = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualSha1.equals(pinnedCmdlineToolsSha1, ignoreCase = true)) {
            zip.delete()
            throw GradleException(
                "Checksum mismatch for $pinnedCmdlineToolsZip: Google's repository " +
                    "manifest SHA-1 is $pinnedCmdlineToolsSha1, the download hashed to " +
                    "$actualSha1 — rejected and the archive was deleted"
            )
        }
        ZipFile(zip).use { z ->
            if (z.entries().asSequence().none { it.name.endsWith("bin/sdkmanager.bat") }) {
                throw GradleException("archive does not contain bin/sdkmanager.bat")
            }
            extractZipEntries(z, extractDir)
        }
        val top = extractDir.listFiles()
            ?.firstOrNull { it.isDirectory && it.resolve("bin/sdkmanager.bat").isFile }
            ?: throw GradleException("extracted archive has no cmdline-tools/bin/sdkmanager.bat")
        val target = sdk.resolve("cmdline-tools/latest")
        if (target.exists() && !target.deleteRecursively()) {
            throw GradleException("cannot replace existing $target")
        }
        target.parentFile.mkdirs()
        // extractDir lives inside the SDK, so this rename stays on one volume.
        if (!top.renameTo(target)) {
            throw GradleException("cannot move extracted cmdline-tools to $target (SDK directory not writable?)")
        }
        extractDir.deleteRecursively()
    } catch (e: Exception) {
        zip.delete()
        extractDir.deleteRecursively()
        throw GradleException(
            "Failed to bootstrap the Android SDK Command-line Tools from $url into " +
                "$sdk: ${e.message}. Install them once via Android Studio > Settings > " +
                "SDK Tools > 'Android SDK Command-line Tools', then rebuild. No manual " +
                "native build or copying is needed afterwards.",
            e
        )
    } finally {
        zip.delete()
    }
    return findSdkManager(sdk)
}

/**
 * Run sdkmanager to install the pinned NDK into sdk. Output goes to a log
 * file; stdin is an empty file so an unaccepted license fails fast instead
 * of hanging — SDK licenses are never accepted on the user's behalf. The
 * process runs on the same compatible JDK the nested AmneziaWG build uses
 * (provisioned on demand). Returns the exit code, or null when the process
 * could not be run or exceeded the timeout.
 */
fun runSdkManager(sdkmanager: File, sdk: File, logFile: File): Int? {
    val isWin = System.getProperty("os.name").lowercase().contains("win")
    val command = buildList {
        if (isWin) addAll(listOf("cmd", "/c", sdkmanager.absolutePath))
        else add(sdkmanager.absolutePath)
        add("--sdk_root=${sdk.absolutePath}")
        add("ndk;$pinnedNdkVersion")
    }
    logFile.parentFile.mkdirs()
    logFile.delete()
    val process = ProcessBuilder(command)
    process.redirectErrorStream(true)
    process.redirectOutput(ProcessBuilder.Redirect.to(logFile))
    val emptyStdin = File(logFile.parentFile, "sdkmanager-stdin.txt")
    if (!emptyStdin.exists()) emptyStdin.writeText("")
    process.redirectInput(ProcessBuilder.Redirect.from(emptyStdin))
    process.environment()["JAVA_HOME"] =
        findCompatibleJdk()?.absolutePath ?: System.getProperty("java.home")
    return try {
        val child = process.start()
        if (!child.waitFor(45, TimeUnit.MINUTES)) {
            child.destroyForcibly()
            null
        } else {
            child.exitValue()
        }
    } catch (e: Exception) {
        null
    }
}

/** The full NDK failure diagnostic: every SDK source, plus install attempts. */
fun ndkNotFoundMessage(attempts: List<String>): String {
    val candidates = sdkDirCandidates()
    val report = if (candidates.isEmpty()) {
        "  (no Android SDK directory could be resolved: no usable sdk.dir in " +
            "local.properties — a fresh git clone contains none until Android " +
            "Studio writes one — and neither \$ANDROID_HOME nor " +
            "\$ANDROID_SDK_ROOT names an existing directory)"
    } else {
        candidates.joinToString("\n") { (source, sdk) ->
            val pinnedDir = sdk.resolve("ndk").resolve(pinnedNdkVersion)
            val others = installedNdkVersions(sdk).filter { it != pinnedNdkVersion }
            val status = when {
                pinnedDir.isDirectory ->
                    "pinned NDK directory exists but lacks the NDK tools " +
                        "(source.properties / ndk-build) — incomplete installation"
                else -> "pinned NDK not present"
            }
            "  - $source -> $sdk: $status" +
                (if (others.isNotEmpty()) "; other NDK version(s) present: $others" else "")
        }
    }
    val ndkHomeEnv = System.getenv("NDK_HOME")?.takeIf { it.isNotBlank() }
    val attemptsText = if (attempts.isEmpty()) {
        ""
    } else {
        "Automatic installation attempts:\n" +
            attempts.joinToString("\n") { "  - $it" } + "\n"
    }
    return (
        "Android NDK $pinnedNdkVersion not found. Checked every SDK source:\n" +
            "$report\n" +
            "  - \$NDK_HOME: " + (ndkHomeEnv ?: "not set") + "\n" +
            attemptsText +
            "Install the pinned NDK once via Android Studio > SDK Manager > " +
            "SDK Tools > NDK (Side by side) $pinnedNdkVersion, or from a " +
            "terminal: sdkmanager \"ndk;$pinnedNdkVersion\" (accept the SDK " +
            "licenses when prompted; Gradle cannot accept them for you). If " +
            "your SDK lives at a path none of the sources above list, open " +
            "the project in Android Studio once (it writes local.properties) " +
            "or set ANDROID_HOME to that SDK path. No manual native build or " +
            "copying is needed once the pinned NDK exists."
        )
}

/**
 * Install the pinned NDK through the SDK's official sdkmanager when it is
 * missing or incomplete (e.g. a partially extracted
 * <sdk>/ndk/26.1.10909125 directory whose tools are absent). An incomplete
 * directory at exactly the pinned path is removed first so sdkmanager
 * performs a clean install. Success is returned only after isValidNdkDir
 * passes on the real files; NDK 30.0.16248370 is never substituted. Throws
 * the full diagnostic when nothing could be installed.
 */
fun installPinnedNdk(): File {
    val attempts = mutableListOf<String>()
    for ((source, sdk) in sdkDirCandidates()) {
        val pinnedDir = sdk.resolve("ndk").resolve(pinnedNdkVersion)
        val sdkmanager = try {
            ensureSdkManager(sdk)
        } catch (e: GradleException) {
            attempts += "$source -> $sdk: ${e.message}"
            continue
        } ?: run {
            attempts += "$source -> $sdk: no sdkmanager found (Android SDK " +
                "Command-line Tools not installed)"
            continue
        }
        if (pinnedDir.isDirectory && !isValidNdkDir(pinnedDir)) {
            // Only ever remove the exact pinned path inside a real ndk/
            // directory, and only while it is provably incomplete.
            if (pinnedDir.parentFile?.name == "ndk" && pinnedDir.deleteRecursively()) {
                attempts += "$source -> $sdk: removed incomplete pinned NDK directory before reinstalling"
            } else {
                attempts += "$source -> $sdk: incomplete pinned NDK directory " +
                    "$pinnedDir could not be removed"
                continue
            }
        }
        attempts += "$source -> $sdk: running ${sdkmanager.name} \"ndk;$pinnedNdkVersion\""
        val logFile = repoRootDir.resolve(".gradle/hardvpn/sdkmanager.log")
        val exit = runSdkManager(sdkmanager, sdk, logFile)
        val tail = if (logFile.isFile) {
            logFile.readLines().takeLast(20).joinToString("\n")
        } else {
            "(no sdkmanager output)"
        }
        if (isValidNdkDir(pinnedDir)) {
            logger.lifecycle(
                "Installed Android NDK $pinnedNdkVersion via sdkmanager (exit=$exit):\n$tail"
            )
            return pinnedDir
        }
        val logText = if (logFile.isFile) logFile.readText() else ""
        attempts += "sdkmanager exited with $exit but the pinned NDK is still " +
            "not usable. Last output:\n$tail"
        if (logText.contains("license", ignoreCase = true)) {
            attempts += "SDK license not accepted — accept it in Android Studio " +
                "(SDK Manager prompt) or run 'sdkmanager --licenses'; Gradle " +
                "cannot accept SDK licenses for you."
        }
    }
    throw GradleException(ndkNotFoundMessage(attempts))
}

/** Packaged ABIs, honoring the same ABI_FILTERS override as the android block. */
fun packagedAbis(): List<String> =
    providers.gradleProperty("ABI_FILTERS").orNull
        ?.split(';')?.filter { it.isNotBlank() }
        ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

/** Git Bash executable on Windows (needed to run compile-hevtun.sh), when findable. */
fun findGitBash(): File? {
    System.getenv("PATH").orEmpty().split(File.pathSeparator)
        .map { File(it, "bash.exe") }.firstOrNull { it.isFile }
        ?.let { return it }
    return listOf(
        "C:/Program Files/Git/bin/bash.exe",
        "C:/Program Files/Git/usr/bin/bash.exe",
        "C:/Program Files (x86)/Git/bin/bash.exe",
    ).map { File(it) }.firstOrNull { it.isFile }
}

/** Major version from a `java.version` string ("25.0.4" -> 25, "17.0.9" -> 17, "1.8.0_292" -> 8). */
fun javaMajorVersion(version: String?): Int? {
    val parts = version?.trim()?.split('.', '_', '-')?.mapNotNull { it.toIntOrNull() }
        ?: return null
    if (parts.isEmpty()) return null
    return if (parts[0] == 1 && parts.size > 1) parts[1] else parts[0]
}

/** Major JDK version from a JDK home's `release` file, when readable. */
fun jdkMajorVersion(jdkHome: File): Int? {
    val release = jdkHome.resolve("release")
    if (!release.isFile) return null
    return try {
        release.readLines().firstOrNull { it.startsWith("JAVA_VERSION=") }
            ?.substringAfter('=')
            ?.trim()
            ?.trim('"')
            ?.let { javaMajorVersion(it) }
    } catch (e: Exception) {
        null
    }
}

/**
 * A JDK home usable for the nested AmneziaWG Gradle 8.13 build: it must
 * contain a `java` binary and be JDK 17-23. Gradle 8.13 cannot run on
 * JDK 24+ (per Gradle's compatibility matrix, running on Java 24 arrived
 * in Gradle 8.14 and on Java 25 in Gradle 9.1.0), while AGP 8.13.0
 * requires JDK 17+ — so 17-23 is the exact supported window.
 */
fun isCompatibleJdkHome(jdkHome: File): Boolean {
    if (!jdkHome.isDirectory) return false
    val hasJava = jdkHome.resolve("bin/java").isFile || jdkHome.resolve("bin/java.exe").isFile
    if (!hasJava) return false
    val major = jdkMajorVersion(jdkHome) ?: return false
    return major in 17..23
}

/**
 * A JDK 17-23 home for the nested AmneziaWG Gradle 8.13 build, when one
 * can be located. Searches, in order: an explicit override (the
 * `AWG_JAVA_HOME` Gradle property or environment variable — the escape
 * hatch for Android Studio installs in locations no scan can guess), this
 * daemon's own JVM (the common case, when it is JDK 17-23), the Android
 * Studio bundled JBR (JDK 17 or 21 — default install paths, JetBrains
 * Toolbox installs, and `Android Studio*.app` bundles), the JAVA_HOME
 * environment variable, then common JDK install locations. Each candidate
 * is validated by its `release` file, so a JDK 24/25 installation is
 * never selected (Gradle 8.13 rejects both). When nothing is found on a
 * Windows x64 machine, provisionTemurin21Jdk() downloads and SHA-256
 * verifies a pinned Eclipse Temurin 21 as a last resort.
 */
fun findCompatibleJdk(): File? {
    val override = providers.gradleProperty("AWG_JAVA_HOME").orNull?.takeIf { it.isNotBlank() }
        ?: System.getenv("AWG_JAVA_HOME")?.takeIf { it.isNotBlank() }
    if (override != null) {
        val overrideHome = File(override)
        if (!isCompatibleJdkHome(overrideHome)) {
            throw GradleException(
                "AWG_JAVA_HOME is set to \"$override\", but that is not a JDK 17-23 " +
                    "installation (a java binary and a readable release file are " +
                    "required; Gradle 8.13, used by the pinned amneziawg-android " +
                    "submodule, cannot run on JDK 24+). Point AWG_JAVA_HOME at a " +
                    "JDK 17-23 home (Android Studio's bundled jbr qualifies), or " +
                    "unset it to let the build locate one automatically."
            )
        }
        return overrideHome
    }
    val candidates = mutableListOf<File>()
    System.getProperty("java.home")?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
    val os = System.getProperty("os.name").lowercase()
    val home = System.getProperty("user.home").orEmpty()
    if (os.contains("win")) {
        candidates += File("C:/Program Files/Android/Android Studio/jbr")
        System.getenv("ProgramFiles")?.let { candidates += File(it, "Android/Android Studio/jbr") }
        System.getenv("ProgramFiles(x86)")?.let { candidates += File(it, "Android/Android Studio/jbr") }
        candidates += File("C:/Program Files (x86)/Android/Android Studio/jbr")
        // JetBrains Toolbox installs: %LOCALAPPDATA%\JetBrains\Toolbox\apps\AndroidStudio*\jbr
        System.getenv("LOCALAPPDATA")?.let { localAppData ->
            File(localAppData, "JetBrains/Toolbox/apps").listFiles()
                ?.filter { it.isDirectory && it.name.startsWith("AndroidStudio") }
                ?.forEach { candidates += it.resolve("jbr") }
        }
    } else if (os.contains("mac")) {
        File("/Applications").listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("Android Studio") }
            ?.forEach { candidates += it.resolve("Contents/jbr/Contents/Home") }
        File(home, "Library/Application Support/JetBrains/Toolbox/apps").listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("AndroidStudio") }
            ?.forEach { candidates += it.resolve("jbr/Contents/Home") }
    } else {
        candidates += File("/opt/android-studio/jbr")
        candidates += File("/usr/local/android-studio/jbr")
        File(home, ".local/share/JetBrains/Toolbox/apps").listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("AndroidStudio") }
            ?.forEach { candidates += it.resolve("jbr") }
    }
    System.getenv("JAVA_HOME")?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
    if (os.contains("win")) {
        val programFiles = System.getenv("ProgramFiles") ?: "C:/Program Files"
        listOf("Java", "Eclipse Adoptium", "Microsoft", "Zulu", "Amazon Corretto", "BellSoft")
            .forEach { vendor ->
                File(programFiles, vendor).listFiles()
                    ?.filter { it.isDirectory }
                    ?.forEach { candidates += it }
            }
    }
    return candidates.firstOrNull { isCompatibleJdkHome(it) } ?: provisionTemurin21Jdk()
}

// --- Automatic JDK 21 provisioning for the nested AmneziaWG build ---
//
// When discovery finds no JDK 17-23 (fresh Windows clone where Android
// Studio sits in a path no scan covers, no JAVA_HOME, daemon on JDK 25),
// a pinned Eclipse Temurin 21 build is downloaded from the official
// adoptium/temurin21-binaries GitHub release and verified against the
// SHA-256 published with that release asset before it is unpacked. The
// JDK lands under the gitignored .gradle/hardvpn/jdks directory of this
// checkout and is reused by later builds. Only the nested Gradle 8.13
// process runs on it — the main project's daemon JVM is never changed.

/** Pinned Temurin 21 release: tag, asset name, and the asset's SHA-256. */
val provisionedJdkZip = "OpenJDK21U-jdk_x64_windows_hotspot_21.0.13.1_2.zip"
val provisionedJdkSha256 =
    "bbebea1469996b276683c9299c227b294f85c847039c82633218186a4ad4fbf2"
val provisionedJdkUrl =
    "https://github.com/adoptium/temurin21-binaries/releases/download/" +
        "jdk-21.0.13.1%2B2/$provisionedJdkZip"

/**
 * A pinned Eclipse Temurin 21 (JDK, Windows x64) home, downloaded and
 * SHA-256-verified on first use. Returns null on other platforms or
 * architectures, where discovery (Android Studio JBR, JAVA_HOME, …) or an
 * explicit AWG_JAVA_HOME remains the answer; download or verification
 * failures raise a clear error instead of silently continuing.
 */
fun provisionTemurin21Jdk(): File? {
    val os = System.getProperty("os.name").lowercase()
    if (!os.contains("win")) return null
    val arch = System.getProperty("os.arch").lowercase()
    if (arch != "x86_64" && arch != "amd64") return null
    val base = repoRootDir.resolve(".gradle/hardvpn/jdks")
    val target = base.resolve("temurin-21.0.13.1-2")
    if (isCompatibleJdkHome(target)) return target
    if (target.exists()) target.deleteRecursively()
    logger.lifecycle(
        "No JDK 17-23 found; downloading pinned Eclipse Temurin 21 " +
            "(jdk-21.0.13.1+2) to $target"
    )
    val zip = base.resolve("temurin21.zip.part")
    val extractDir = base.resolve(".extract-tmp")
    try {
        base.mkdirs()
        zip.delete()
        extractDir.deleteRecursively()
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = URL(provisionedJdkUrl).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 30_000
        connection.readTimeout = 120_000
        connection.setRequestProperty("User-Agent", "HardVPN-Gradle")
        connection.inputStream.use { input ->
            zip.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actual.equals(provisionedJdkSha256, ignoreCase = true)) {
            throw GradleException(
                "SHA-256 mismatch for $provisionedJdkZip: expected " +
                    "$provisionedJdkSha256, got $actual — download rejected"
            )
        }
        ZipFile(zip).use { z -> extractZipEntries(z, extractDir) }
        val top = extractDir.listFiles()?.firstOrNull { isCompatibleJdkHome(it) }
            ?: throw GradleException("downloaded archive contains no JDK 17-23 home")
        if (!top.renameTo(target)) {
            throw GradleException("cannot move extracted JDK to $target")
        }
        extractDir.deleteRecursively()
    } catch (e: Exception) {
        zip.delete()
        extractDir.deleteRecursively()
        if (e is GradleException) throw e
        throw GradleException(
            "Automatic JDK 21 provisioning failed (${e.message}). The nested " +
                "amneziawg-android build needs a JDK 17-23 and none was found " +
                "on this machine; check the connection to github.com, or set " +
                "the AWG_JAVA_HOME Gradle property / environment variable to " +
                "an existing JDK 17-23 home, then rebuild.",
            e
        )
    } finally {
        zip.delete()
    }
    if (!isCompatibleJdkHome(target)) {
        throw GradleException("provisioned JDK at $target failed validation after extraction")
    }
    return target
}

// Automatic HEV native-library provisioning.
//
// compile-hevtun.sh (repository root) builds libhev-socks5-tunnel.so and
// libhevsockstun.so from the pinned hev-socks5-tunnel submodule with
// ndk-build and stages them into V2rayNG/app/libs/<abi>/ itself. This task
// runs that script automatically when any staged library is missing, so a
// fresh clone no longer needs a manual script run; existing staged
// libraries are reused untouched. It uses the same script and staging as
// before — no part of the HEV implementation changes.
val hevLibsDir = layout.projectDirectory.dir("libs")
fun hevLibsPresent(): Boolean = packagedAbis().all { abi ->
    hevLibsDir.file("$abi/libhev-socks5-tunnel.so").asFile.isFile &&
        hevLibsDir.file("$abi/libhevsockstun.so").asFile.isFile
}

val buildHevJniLibs by tasks.registering(Exec::class) {
    description = "Builds and stages the HEV native libraries via compile-hevtun.sh when missing."
    onlyIf { !hevLibsPresent() }
    workingDir(repoRootDir)
    val isWindows = System.getProperty("os.name").lowercase().contains("win")
    isIgnoreExitValue = true
    doFirst {
        val hevDir = repoRootDir.resolve("hev-socks5-tunnel")
        check(hevDir.listFiles()?.isNotEmpty() == true) {
            "hev-socks5-tunnel submodule not found or empty at $hevDir. " +
                "Clone with submodules: git clone --recurse-submodules, or run " +
                "git submodule update --init --recursive."
        }
        // HEV needs any ndk-build-capable NDK (compile-hevtun.sh runs plain
        // ndk-build with APP_PLATFORM=android-24 for the four ABIs):
        // resolveNdkDir() prefers the pinned 26.1.10909125, and when nothing
        // valid exists the pinned NDK is installed through the SDK's own
        // sdkmanager and verified file-by-file before use — NDK 30 is never
        // substituted for it.
        val ndk = resolveNdkDir() ?: installPinnedNdk()
        environment("NDK_HOME", ndk.absolutePath.replace('\\', '/'))
        if (isWindows) {
            val bash = findGitBash() ?: throw GradleException(
                "Git Bash (bash.exe) not found. Building the HEV native libraries on " +
                    "Windows runs compile-hevtun.sh through Git Bash; install Git for " +
                    "Windows (https://git-scm.com/download/win) or add bash.exe to PATH. " +
                    "No manual native build or copying is needed afterwards."
            )
            commandLine(bash.absolutePath, "compile-hevtun.sh")
        } else {
            commandLine("bash", "compile-hevtun.sh")
        }
    }
    doLast {
        if (!hevLibsPresent()) {
            throw GradleException(
                "HEV native build did not stage libhev-socks5-tunnel.so / " +
                    "libhevsockstun.so for ABI(s) ${packagedAbis()} under " +
                    "${hevLibsDir.asFile}. See the compile-hevtun.sh output above for " +
                    "the underlying ndk-build error."
            )
        }
        logger.lifecycle("HEV native libraries staged under ${hevLibsDir.asFile}")
    }
}

// Packaging guard: TProxyService loads "hev-socks5-tunnel" via JNI at runtime.
// If libhev-socks5-tunnel.so is missing from app/libs/<abi>/, the APK still builds
// but crashes on Connect with UnsatisfiedLinkError (observed on a real device).
// Fail APK packaging with an actionable message instead of shipping a broken APK.
// Unit tests and other non-packaging tasks are not affected.
val verifyHevJniLibs by tasks.registering {
    description = "Verifies libhev-socks5-tunnel.so exists for every packaged ABI."
    // Generation always runs (and self-skips when up to date) before verification.
    dependsOn(buildHevJniLibs)
    doLast {
        val libsDir = layout.projectDirectory.dir("libs")
        val missing = packagedAbis().filter { abi ->
            !libsDir.file("$abi/libhev-socks5-tunnel.so").asFile.isFile
        }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Missing libhev-socks5-tunnel.so for ABI(s) $missing under " +
                    "app/libs/<abi>/. The buildHevJniLibs Gradle task builds and " +
                    "stages them automatically via compile-hevtun.sh (requires the " +
                    "hev-socks5-tunnel submodule, an installed Android NDK, and on " +
                    "Windows Git Bash); see its error output above for the missing " +
                    "prerequisite. No manual copying is required."
            )
        }
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("NativeLibs") }
    .configureEach { dependsOn(verifyHevJniLibs) }

// Automatic libv2ray.aar provisioning.
//
// The Xray core ships as libs/libv2ray.aar (consumed by the fileTree
// dependency below). It used to be copied by hand after every fresh clone,
// and without it compilation fails with unresolved `go.Seq` / `libv2ray.*`
// references. This task mirrors the official v2rayNG GitHub Actions step
// ("Download libv2ray" in .github/workflows/build.yml): it fetches the
// official AndroidLibXrayLite release AAR. The version is pinned to the tag
// of the AndroidLibXrayLite submodule (b5a3770 = v26.11.9); when the
// submodule is ever bumped, update this pin to its new tag. The download
// runs once (skipped when the file already exists, e.g. in CI where the
// workflow step provides it) and is verified to be a real ZIP/AAR before
// being installed, so a failed download never leaves a corrupt file behind.
val libv2rayVersion = "v26.11.9"
val libv2rayDownloadUrl =
    "https://github.com/2dust/AndroidLibXrayLite/releases/download/$libv2rayVersion/libv2ray.aar"
// Destination is always resolved relative to this Gradle project directory
// (V2rayNG/app), never from any absolute local path.
val libv2rayAarFile = layout.projectDirectory.file("libs/libv2ray.aar")

/**
 * A file only counts as a usable libv2ray.aar when it is a real, readable ZIP
 * archive with the entries an Android library must have. This prevents a
 * truncated or corrupt leftover from being mistaken for a valid download.
 */
fun isValidLibv2rayAar(file: File): Boolean {
    if (!file.isFile || file.length() < 1_000_000) return false
    return try {
        ZipFile(file).use { zip ->
            zip.getEntry("AndroidManifest.xml") != null && zip.getEntry("classes.jar") != null
        }
    } catch (e: Exception) {
        false
    }
}

val downloadLibv2ray by tasks.registering {
    description = "Downloads the pinned official libv2ray.aar ($libv2rayVersion) into app/libs."
    outputs.file(libv2rayAarFile)
    // Subsequent builds skip the download entirely when the AAR is valid.
    outputs.upToDateWhen { isValidLibv2rayAar(libv2rayAarFile.asFile) }
    doLast {
        val target = libv2rayAarFile.asFile
        if (isValidLibv2rayAar(target)) {
            logger.lifecycle("libv2ray.aar $libv2rayVersion already present and valid at $target; skipping download.")
            return@doLast
        }
        target.parentFile.mkdirs()
        val temp = File(target.parentFile, "libv2ray.aar.download")
        temp.delete()
        // NOTE: never write java.net.URL fully-qualified in a Gradle Kotlin
        // DSL script: `java` resolves to the java plugin extension accessor
        // there and fails sync with "Unresolved reference: net". Use the
        // imports at the top of this script instead.
        val url = URL(libv2rayDownloadUrl)
        try {
            val connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            connection.setRequestProperty("User-Agent", "HardVPN-Gradle")
            connection.inputStream.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            check(isValidLibv2rayAar(temp)) {
                "downloaded file is not a valid AAR/ZIP (${temp.length()} bytes)"
            }
            // Install only the fully downloaded, validated file; the
            // destination is never touched by a partial download.
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            check(isValidLibv2rayAar(target)) { "installed file failed validation" }
            logger.lifecycle("Downloaded libv2ray.aar $libv2rayVersion (${target.length()} bytes) to $target")
        } catch (e: Exception) {
            temp.delete()
            throw GradleException(
                "Failed to download libv2ray.aar from $libv2rayDownloadUrl to $target. " +
                    "Check your internet connection and run the Gradle sync/build again. " +
                    "No manual download or copying is required once the download succeeds.",
                e
            )
        }
    }
}
tasks.named("preBuild") { dependsOn(downloadLibv2ray) }

// Automatic AmneziaWG tunnel AAR provisioning.
//
// The WireGuard section compiles against libs/amneziawg-tunnel.aar, which is
// built from the pinned amneziawg-android submodule (there is no official
// downloadable AAR, and none may be substituted). Without it, compilation
// fails with unresolved org.amnezia.awg.* references in WireGuardEngine and
// cascading type-inference errors in its callers. This task builds the AAR
// with the submodule's own Gradle wrapper the first time it is needed and
// skips itself while a valid AAR is present. No Go installation is required:
// the submodule's own build (tunnel/tools/libwg-go/Makefile) downloads its
// pinned Go toolchain (GO_VERSION there) into the Gradle cache and builds
// amneziawg-go with it. Real prerequisites: the submodule checkout, Android
// SDK platform 36 and NDK 26.1.10909125 (the versions the submodule itself
// pins in its settings.gradle.kts; AGP can auto-download them when SDK
// licenses are accepted), and internet access for that one-time Go
// toolchain download.
val awgAarFile = layout.projectDirectory.file("libs/amneziawg-tunnel.aar")
// The submodule lives at the repository root; the :app project directory is
// <repo>/V2rayNG/app, so two levels up.
val awgSubmoduleDir = layout.projectDirectory.asFile.parentFile.parentFile.resolve("amneziawg-android")
val awgBuiltAar = awgSubmoduleDir.resolve("tunnel/build/outputs/aar/tunnel-release.aar")

/**
 * Apply amneziawg-windows.patch (repository root) to the pinned
 * amneziawg-android checkout: Windows host-compiler selection for elf-cleaner,
 * plus portable locking and a Windows Go toolchain download in libwg-go.
 *
 * Deterministic and idempotent on every host:
 *  - git is handed an LF copy of the patch and the touched files are
 *    normalized to LF first, so a core.autocrlf checkout (Git for Windows
 *    default; this repository ships no .gitattributes) cannot fail the byte
 *    comparison on line endings alone;
 *  - a checkout already carrying THIS patch is recognized by the reverse
 *    check first and left untouched — never applied twice;
 *  - a checkout that is neither pristine nor carrying this patch (for
 *    example after the patch is revised in place while an earlier
 *    version's edits remain) gets exactly the touched files
 *    restored from the submodule's own index — the pinned content, never a
 *    new revision — after which the forward check must pass;
 *  - every failure stops the build with git's own diagnostic; no native
 *    build step is ever skipped and the pinned revision is never changed.
 */
fun applyAwgWindowsPatch(submoduleDir: File) {
    val patchFile = repoRootDir.resolve("amneziawg-windows.patch")
    if (!patchFile.isFile) {
        throw GradleException("missing ${patchFile.name} at the repository root")
    }
    fun git(vararg args: String): Pair<Int, String> {
        val process = ProcessBuilder(listOf("git", "-C", submoduleDir.absolutePath) + args)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        return process.waitFor() to output
    }
    // The files this patch touches, taken from the patch itself so the two
    // stay in sync if the patch ever gains or drops a file.
    val patchedPaths = patchFile.readLines()
        .filter { it.startsWith("+++ b/") }
        .map { it.removePrefix("+++ b/") }
    if (patchedPaths.isEmpty()) {
        throw GradleException("${patchFile.name} contains no +++ b/ file headers")
    }
    // Hand git an LF copy of the patch: the same autocrlf checkout that
    // affects the submodule can hold the patch file itself with CRLF. A
    // unique temp name keeps concurrent builds from sharing one file; it is
    // removed when the (daemon) JVM exits.
    val lfPatch = File.createTempFile("amneziawg-windows", ".patch").apply {
        writeText(patchFile.readText(Charsets.UTF_8).replace("\r\n", "\n"), Charsets.UTF_8)
        deleteOnExit()
    }
    // Normalize the touched files to LF in place — rewritten only when a CR
    // is present (a byte-for-byte no-op on the LF trees that CI and Linux
    // use), content otherwise untouched.
    for (relative in patchedPaths) {
        val target = submoduleDir.resolve(relative)
        if (!target.isFile) continue
        val text = target.readText(Charsets.UTF_8)
        if (text.contains('\r')) {
            target.writeText(text.replace("\r\n", "\n"), Charsets.UTF_8)
        }
    }
    val (reverseOk, _) = git("apply", "--reverse", "--check", lfPatch.absolutePath)
    if (reverseOk == 0) return // already applied on a previous run
    val (forwardOk, forwardOutput) = git("apply", "--check", lfPatch.absolutePath)
    if (forwardOk != 0) {
        // Neither direction matches: the working tree is neither the pristine
        // pin nor this patch — confirmed. How it got there is not statically
        // provable; a likely explanation is an EARLIER version of this patch
        // left applied by a previous build (the patch is revised in place, so
        // its reverse check cannot recognize older edits).
        // Restore exactly the touched files from the submodule's own index —
        // the pinned content, never a different revision — writing canonical
        // LF bytes, then require the forward check to pass before applying.
        val (restored, restoreOutput) = git(
            "-c", "core.autocrlf=false", "checkout", "--", *patchedPaths.toTypedArray()
        )
        if (restored != 0) {
            throw GradleException(
                "amneziawg-windows.patch does not apply to the pinned amneziawg-android checkout " +
                    "and the pinned files could not be restored:\n" + forwardOutput + restoreOutput
            )
        }
        val (recheckOk, recheckOutput) = git("apply", "--check", lfPatch.absolutePath)
        if (recheckOk != 0) {
            throw GradleException(
                "amneziawg-windows.patch does not apply to the pinned amneziawg-android checkout " +
                    "even after restoring the pinned file contents (is the submodule checkout " +
                    "at the pinned revision?):\n" + recheckOutput
            )
        }
    }
    val (applied, applyOutput) = git("apply", lfPatch.absolutePath)
    if (applied != 0) {
        throw GradleException("failed to apply amneziawg-windows.patch:\n" + applyOutput)
    }
}

fun isValidAwgAar(file: File): Boolean {
    if (!file.isFile || file.length() < 100_000) return false
    return try {
        ZipFile(file).use { zip ->
            zip.getEntry("classes.jar") != null &&
                zip.entries().asSequence().any { it.name.startsWith("jni/") && it.name.endsWith(".so") }
        }
    } catch (e: Exception) {
        false
    }
}

val buildAwgTunnelAar by tasks.registering(Exec::class) {
    description = "Builds libs/amneziawg-tunnel.aar from the pinned amneziawg-android submodule."
    outputs.file(awgAarFile)
    outputs.upToDateWhen { isValidAwgAar(awgAarFile.asFile) }
    onlyIf { !isValidAwgAar(awgAarFile.asFile) }
    workingDir(awgSubmoduleDir)
    val isWindows = System.getProperty("os.name").lowercase().contains("win")
    isIgnoreExitValue = true
    doFirst {
        check(
            awgSubmoduleDir.resolve("tunnel/build.gradle.kts").isFile &&
                awgSubmoduleDir.resolve("gradlew").isFile
        ) {
            "amneziawg-android submodule not found (or incomplete) at $awgSubmoduleDir. " +
                "Clone with submodules: git clone --recurse-submodules, or run " +
                "git submodule update --init --recursive."
        }
        // Apply the Windows-compat patch for the pinned submodule (host-compiler
        // selection for elf-cleaner; portable locking + Windows Go toolchain in
        // libwg-go). Idempotent — never changes the submodule pin.
        applyAwgWindowsPatch(awgSubmoduleDir)
        // The nested AGP pins ndkVersion = 26.1.10909125, so the exact pinned
        // NDK must exist under a candidate SDK root — a legacy ndk-bundle or
        // $NDK_HOME substitute cannot satisfy it. Install it through the
        // SDK's own sdkmanager when it is missing or incomplete (validated
        // on disk before the nested build starts).
        if (resolvePinnedNdk() == null) installPinnedNdk()
        // The pinned submodule ships ONLY the Unix `gradlew` script — there is
        // no gradlew.bat in the upstream repository (verified in its git
        // index), so invoking `gradlew.bat` through cmd fails on Windows with
        // "'gradlew.bat' is not recognized as an internal or external
        // command". The wrapper script is therefore run through a shell on
        // every OS: sh elsewhere, Git Bash on Windows (the same prerequisite
        // the HEV build already needs). Output is captured into a log file
        // inside the command itself, so a failure can be reported precisely
        // (below) instead of surfacing as a bare non-zero exit value.
        // The compatible JDK is selected before the command line is built
        // because it is embedded as -Dorg.gradle.java.home (rationale in
        // the environment comment below).
        val nestedJavaHome = findCompatibleJdk()?.absolutePath ?: throw GradleException(
            "No JDK 17-23 found for the AmneziaWG submodule build. The pinned " +
                "amneziawg-android submodule uses Gradle 8.13, which cannot run " +
                "on JDK 24+ (Java 24 support arrived in Gradle 8.14 and Java 25 " +
                "in Gradle 9.1.0; this project's Gradle 9.8.2 daemon may run on " +
                "JDK 25, but the nested Gradle 8.13 build cannot — it fails with " +
                "the bare JDK version string, e.g. \"25.0.4\"). Install JDK 17 " +
                "or 21 (Android Studio's bundled JBR qualifies), set JAVA_HOME, " +
                "or set the AWG_JAVA_HOME Gradle property / environment variable " +
                "to a JDK 17-23 home, then rebuild. No manual AAR build or " +
                "copying is needed afterwards."
        )
        val nestedJavaHomeArg = nestedJavaHome.replace('\\', '/')
        if (isWindows) {
            val bash = findGitBash() ?: throw GradleException(
                "Git Bash (bash.exe) not found. The AmneziaWG submodule ships only " +
                    "the Unix gradlew script (no gradlew.bat), which Windows cannot " +
                    "run directly; install Git for Windows " +
                    "(https://git-scm.com/download/win) or add bash.exe to PATH. " +
                    "No manual AAR build or copying is needed afterwards."
            )
            // `bash ./gradlew` (not `./gradlew`): a Windows checkout may not
            // carry the script's executable bit, and Git Bash honors it.
            commandLine(
                bash.absolutePath, "-c",
                "bash ./gradlew -Dorg.gradle.java.home=\"$nestedJavaHomeArg\" " +
                    ":tunnel:assembleRelease > awg-build-task.log 2>&1",
            )
        } else {
            commandLine(
                "sh", "-c",
                "./gradlew -Dorg.gradle.java.home=\"$nestedJavaHomeArg\" " +
                    ":tunnel:assembleRelease > awg-build-task.log 2>&1",
            )
        }
        // Environment for the nested Gradle process. Exec inherits this
        // process's environment, but two values are pinned explicitly:
        // - JAVA_HOME: the selected JDK 17-23 home (computed above) for the
        //   nested Gradle 8.13 process. The pinned submodule uses Gradle
        //   8.13, which cannot run on JDK 24+ (Java 24 support arrived in
        //   Gradle 8.14, Java 25 in Gradle 9.1.0): on JDK 25.0.4 the nested
        //   build fails during configuration with the bare version string
        //   ("What went wrong: 25.0.4"). This project's daemon (Gradle
        //   9.8.2) may itself run on JDK 25, so the daemon's JVM is only
        //   reused when it is JDK 17-23; otherwise a compatible JDK is
        //   located (explicit AWG_JAVA_HOME override, Android Studio JBR
        //   including JetBrains Toolbox installs, JAVA_HOME, common
        //   install locations). The Unix gradlew script dies with
        //   "JAVA_HOME is not set and no 'java' command could be found"
        //   when neither JAVA_HOME nor a PATH java reaches the Git
        //   Bash/sh child, and it converts this Windows path via cygpath
        //   on MSYS. JAVA_HOME alone is not sufficient, though:
        //   org.gradle.java.home (in ~/.gradle/gradle.properties or the
        //   submodule's own gradle.properties) overrides JAVA_HOME when
        //   Gradle selects the daemon JVM and would put JDK 24/25 back
        //   onto the nested Gradle 8.13 build. The
        //   -Dorg.gradle.java.home argument embedded in the command line
        //   has higher precedence than every gradle.properties file, so
        //   the nested daemon always runs on the selected JDK.
        // - ANDROID_HOME: the SDK resolved here, injected unconditionally
        //   (overriding any inherited value) so the submodule build always
        //   uses the same SDK this project resolves — a stale environment
        //   variable can no longer point it at a different SDK than the
        //   one holding the pinned NDK (its settings pin SDK platform 36 /
        //   NDK 26.1.10909125, which AGP resolves from this SDK). No Go
        //   check belongs here: the submodule's libwg-go Makefile
        //   downloads its pinned Go toolchain itself.
        environment("JAVA_HOME", nestedJavaHome)
        resolveSdkDir()?.let { environment("ANDROID_HOME", it.absolutePath) }
    }
    doLast {
        val taskLog = awgSubmoduleDir.resolve("awg-build-task.log")
        val logTail = if (taskLog.isFile) {
            val lines = taskLog.readLines()
            // Preserve the full CMake diagnostic: every "CMake Error" block of
            // the nested build carries the file path and line number, which the
            // 40-line tail below no longer reaches once Java stack frames fill
            // it. Prepending the blocks keeps them in the thrown message (and
            // therefore in CI annotations that pattern-match this message)
            // without touching any workflow.
            val cmakeErrors = buildString {
                var i = 0
                while (i < lines.size) {
                    if (lines[i].contains("CMake Error")) {
                        val start = i
                        while (i < lines.size && (i == start || lines[i].isNotBlank())) i++
                        appendLine(lines.subList(start, i).joinToString("\n"))
                    } else i++
                }
            }
            val tail = lines.takeLast(40).joinToString("\n")
            if (cmakeErrors.isEmpty()) tail else cmakeErrors + tail
        } else {
            "(no build log produced)"
        }
        if (!isValidAwgAar(awgBuiltAar)) {
            throw GradleException(
                "AmneziaWG tunnel build failed; no valid AAR at $awgBuiltAar. " +
                    "Submodule build log (CMake errors first, then the last lines):\n$logTail"
            )
        }
        logger.lifecycle("AmneziaWG submodule build log tail:\n${logTail.lines().takeLast(5).joinToString("\n")}")
        awgAarFile.asFile.parentFile.mkdirs()
        awgBuiltAar.copyTo(awgAarFile.asFile, overwrite = true)
        logger.lifecycle("Installed AmneziaWG tunnel AAR built from pinned submodule to ${awgAarFile.asFile}")
    }
}
tasks.named("preBuild") { dependsOn(buildAwgTunnelAar) }

// Same packaging-guard idea for the AmneziaWG tunnel: the WireGuard section's
// engine classes live in libs/amneziawg-tunnel.aar (built from the pinned
// amneziawg-android submodule). Without it the compile errors are obscure;
// fail packaging with the exact remediation instead.
val verifyAwgTunnelAar by tasks.registering {
    description = "Verifies the AmneziaWG tunnel AAR exists in app/libs."
    // Generation always runs (and self-skips when valid) before verification,
    // so verifying can never fail merely because generation had not run yet.
    dependsOn(buildAwgTunnelAar)
    doLast {
        if (!layout.projectDirectory.file("libs/amneziawg-tunnel.aar").asFile.isFile) {
            throw GradleException(
                "Missing libs/amneziawg-tunnel.aar. It is normally built automatically " +
                    "by the buildAwgTunnelAar Gradle task from the pinned amneziawg-android " +
                    "submodule (requires the submodule checkout, Android SDK platform 36 " +
                    "and NDK 26.1.10909125; its Go toolchain is downloaded automatically " +
                    "by the submodule build). See docs/HARDVPN_BUILD.md."
            )
        }
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("NativeLibs") }
    .configureEach { dependsOn(verifyAwgTunnelAar) }

dependencies {
    // Core Libraries
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    // AmneziaWG tunnel AAR (libs/amneziawg-tunnel.aar, built from the pinned
    // amneziawg-android submodule — see docs/HARDVPN_BUILD.md) is a flat-file
    // dependency, so its own Maven dependencies are declared here explicitly.
    implementation("androidx.annotation:annotation:1.7.1")
    implementation("androidx.collection:collection:1.4.0")

    // OpenVPN 3 core with its JNI layer, built from the pinned submodules by CMake.
    implementation(project(":openvpn"))

    // AndroidX Core Libraries
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)

    // Compose Libraries
    implementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coil.compose)

    debugImplementation(libs.androidx.compose.ui.tooling)

    // Data and Storage Libraries
    implementation(libs.mmkv.static)
    implementation(libs.gson)
    implementation(libs.okhttp)

    // Reactive and Utility Libraries
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)

    // QR Code: ZXing
    implementation(libs.core) // zxing core

    // AndroidX Lifecycle and Architecture Components
    implementation(libs.lifecycle.viewmodel.ktx)
    implementation(libs.lifecycle.runtime.ktx)

    // Background Task Libraries
    implementation(libs.work.runtime.ktx)
    implementation(libs.work.multiprocess)

    // Reorderable list
    implementation(libs.reorderable)

    // Testing Libraries
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
}
