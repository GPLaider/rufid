import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val includePayloads = providers.gradleProperty("rufid.includePayloads")
    .map { !it.equals("false", ignoreCase = true) }
    .orElse(true)

// Optional native comparison only. Plain Gradle builds remain Kotlin-only.
val nativeReadback = providers.gradleProperty("rufid.nativeReadback")
    .map { it.toBooleanStrict() }.orElse(false).get()
val readbackLibs = layout.buildDirectory.dir("generated/readback-libs")
val buildReadback = if (nativeReadback) {
    val ndk = providers.environmentVariable("ANDROID_NDK_HOME").orNull
        ?: error("Set ANDROID_NDK_HOME for -Prufid.nativeReadback=true")
    val os = System.getProperty("os.name").lowercase()
    val host = when {
        os.contains("mac") -> "darwin-x86_64"
        os.contains("windows") -> "windows-x86_64"
        else -> "linux-x86_64"
    }
    val clang = file(ndk + "/toolchains/llvm/prebuilt/" + host + "/bin/" +
        if (host.startsWith("windows")) "clang.exe" else "clang")
    val source = file("src/main/cpp/rufid_readback.c")
    val abis = mapOf(
        "arm64-v8a" to "aarch64-linux-android24",
        "armeabi-v7a" to "armv7a-linux-androideabi24",
        "x86" to "i686-linux-android24",
        "x86_64" to "x86_64-linux-android24",
    )
    abis.map { (abi, target) ->
        tasks.register<Exec>("compileReadback" + abi.replace("-", "").replace("_", "")) {
            val out = readbackLibs.get().file(abi + "/librufid_readback_v1.so").asFile
            inputs.files(source, clang, file(ndk + "/source.properties"))
            inputs.property("abi", target)
            outputs.file(out)
            commandLine(clang, "--target=" + target, "-std=c11", "-O3", "-fPIC", "-fvisibility=hidden",
                "-Wall", "-Wextra", "-Werror", "-shared", "-Wl,-z,defs,-z,relro,-z,now",
                "-Wl,-z,max-page-size=16384", "-Wl,--build-id=sha1", "-Wl,-soname," + out.name,
                source, "-o", out)
        }
    }
} else emptyList()

val robolectricSdkCoords = listOf(
    "org.robolectric:android-all-instrumented:8.1.0-robolectric-4611349-i7",
    "org.robolectric:android-all-instrumented:11-robolectric-6757853-i7",
    "org.robolectric:android-all-instrumented:13-robolectric-9030017-i7",
    "org.robolectric:android-all-instrumented:14-robolectric-10818077-i7",
    "org.robolectric:android-all-instrumented:16-robolectric-13921718-2-i7",
)
val expectedRobolectricReleases = mapOf(
    "8.1.0" to 27,
    "11" to 30,
    "13" to 33,
    "14" to 34,
    "16" to 36,
)
val actualRobolectricReleases = robolectricSdkCoords.map { coord ->
    coord.substringAfterLast(':').substringBefore("-robolectric-")
}
val expectedRobolectricLabels = expectedRobolectricReleases.entries.joinToString { (release, api) ->
    "API $api ($release)"
}
check(actualRobolectricReleases.size == expectedRobolectricReleases.size &&
    actualRobolectricReleases.toSet() == expectedRobolectricReleases.keys) {
    "Pinned Robolectric SDK fixtures must contain exactly one each of $expectedRobolectricLabels. " +
        "A Robolectric update must be paired with its DefaultSdkProvider mapping. Found $actualRobolectricReleases."
}
val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdks")
val prepareRobolectricSdks by tasks.registering(Sync::class) {
    // Resolve each SDK version in its own detached configuration so Gradle does not conflict-resolve them down to the highest version.
    from(robolectricSdkCoords.map { coord ->
        configurations.detachedConfiguration(dependencies.create(coord)).apply {
            isTransitive = false
        }
    })
    into(robolectricSdkDir)
}

android {
    namespace = "io.github.rufid"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.rufid"
        minSdk = 24
        targetSdk = 36
        versionCode = 10
        versionName = "1.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "INCLUDE_PAYLOADS", includePayloads.get().toString())
        buildConfigField("boolean", "NATIVE_READBACK", nativeReadback.toString())
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    packaging {
        resources {
            excludes += "META-INF/version-control-info.textproto"
        }
        // Extract jniLibs to nativeLibraryDir so PIE tools (mkntfs/stream) are executable files.
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.dependsOn(prepareRobolectricSdks)
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.absolutePath)
        }
    }

    lint {
        checkTestSources = false
    }

    bundle {
        language {
            enableSplit = false
        }
    }

    sourceSets {
        getByName("main") {
            if (nativeReadback) jniLibs.srcDir(readbackLibs)
            if (includePayloads.get()) {
                java.srcDir("src/payloads/java")
                assets.srcDir(rootProject.layout.projectDirectory.dir("payloads/out/assets"))
                jniLibs.srcDir(rootProject.layout.projectDirectory.dir("payloads/out/jniLibs"))
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

val layoutFuzzer by configurations.creating {
    isCanBeConsumed = false
}
val jazzerVersion = "0.30.0"

dependencies {
    implementation(project(":libusboid-android"))
    testImplementation("com.code-intelligence:jazzer-api:$jazzerVersion")
    layoutFuzzer("com.code-intelligence:jazzer:$jazzerVersion")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    val sevenZipAar = rootProject.layout.projectDirectory.file("payloads/out/aar/sevenzipjbinding.aar").asFile
    if (includePayloads.get() && sevenZipAar.isFile) {
        implementation(files(sevenZipAar))
    }
}

tasks.register<JavaExec>("fuzzPartitionLayouts") {
    group = "verification"
    description = "Check MBR and GPT layout arithmetic for 10,000 generated disk plans."
    val tests = tasks.named<Test>("testDebugUnitTest").get()
    classpath(layoutFuzzer, tests.classpath)
    maxHeapSize = "512m"
    mainClass.set("com.code_intelligence.jazzer.Jazzer")
    args(
        "--target_class=io.github.rufid.partition.PartitionLayoutFuzzer",
        "--instrumentation_includes=io.github.rufid.partition.**",
        "-runs=10000",
    )
    providers.gradleProperty("rufid.layoutSeed").orNull?.let { args("-seed=${it.toUInt()}") }
    workingDir = layout.buildDirectory.dir("layout-fuzz").get().asFile
    doFirst { workingDir.mkdirs() }
}

tasks.register("verifyPayloadStage") {
    onlyIf { includePayloads.get() }
    doLast {
        val payloadOut = rootProject.layout.projectDirectory.dir("payloads/out").asFile
        val assets = payloadOut.resolve("assets")
        val jniLibs = payloadOut.resolve("jniLibs")
        check(assets.exists() || jniLibs.exists()) {
            "Payload packaging is enabled, but payloads/out has no staged assets or native libraries."
        }
        val requiredAbis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        val requiredWimLibraries = listOf("libwimutils.so", "librufidwim.so")
        val requiredNtfsTools = listOf("librufidmkntfs.so", "librufidntfsstream.so")
        val requiredNativeLibraries = requiredWimLibraries + requiredNtfsTools
        val missingNativeLibraries = requiredAbis.flatMap { abi ->
            requiredNativeLibraries.mapNotNull { library ->
                "jniLibs/$abi/$library".takeUnless { payloadOut.resolve(it).isFile }
            }
        }
        check(missingNativeLibraries.isEmpty()) {
            "Payload packaging is enabled, but native payload tools are incomplete: ${missingNativeLibraries.joinToString()}."
        }
        val shaMismatch = requiredAbis.flatMap { abi ->
            requiredNativeLibraries.mapNotNull { library ->
                val so = payloadOut.resolve("jniLibs/$abi/$library")
                val sidecar = payloadOut.resolve("jniLibs/$abi/$library.sha256")
                when {
                    !sidecar.isFile -> "jniLibs/$abi/$library.sha256 missing"
                    else -> {
                        val expected = sidecar.readText().trim().substringBefore(' ').lowercase()
                        val digest = MessageDigest.getInstance("SHA-256").digest(so.readBytes())
                        val actual = digest.joinToString("") { byte ->
                            "%02x".format(byte)
                        }
                        "jniLibs/$abi/$library sha mismatch".takeUnless { expected == actual }
                    }
                }
            }
        }
        check(shaMismatch.isEmpty()) {
            "Native library SHA-256 sidecar mismatch: ${shaMismatch.joinToString()}"
        }
        check(payloadOut.resolve("jniLibs/ntfs3g.source.txt").isFile) {
            "Payload packaging is enabled, but jniLibs/ntfs3g.source.txt source manifest is missing."
        }
        check(payloadOut.resolve("aar/sevenzipjbinding.aar").isFile) {
            "Payload packaging is enabled, but the 7-Zip-JBinding Android runtime AAR is missing."
        }
        val dos = assets.resolve("payloads/dos/freedos.img")
        val dosArchive = assets.resolve("payloads/dos/freedos.7z")
        for (file in listOf(dos, dosArchive)) {
            val checksum = File("$file.sha256")
            check(file.isFile && checksum.isFile) { "Missing FreeDOS payload or checksum for ${file.name}." }
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            check(checksum.readText().trim() == digest.digest().joinToString("") { "%02x".format(it) }) {
                "FreeDOS SHA-256 mismatch for ${file.name}."
            }
        }
        val sizeFile = File("$dos.size")
        check(dos.length() == 32L * 1024 * 1024 && sizeFile.isFile && sizeFile.readText().trim().toLongOrNull() == dos.length()) {
            "Incorrect FreeDOS image size. Rebuild the payloads."
        }
        val mbr = ByteBuffer.wrap(dos.inputStream().use { it.readNBytes(512) }).order(ByteOrder.LITTLE_ENDIAN)
        check(mbr.getShort(510) == 0xaa55.toShort() && mbr.get(446) == 0x80.toByte() &&
            mbr.get(450) == 0x0e.toByte() && mbr.getInt(454) == 2048 && mbr.getInt(458) == 63488
        ) {
            "FreeDOS needs an active FAT16 LBA partition. Rebuild the payloads."
        }
        val helper = assets.resolve("payloads/uefi/uefi-ntfs.img")
        val helperHash = File("$helper.sha256")
        val helperManifest = File("$helper.source.txt")
        check(helper.isFile && helperHash.isFile && helperManifest.isFile) {
            "The UEFI:NTFS image, checksum or source manifest is missing. Rebuild the payloads."
        }
        val actualHash = MessageDigest.getInstance("SHA-256").digest(helper.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(helperHash.readText().trim() == actualHash) { "UEFI:NTFS image SHA-256 mismatch." }
        val pins = Properties().apply {
            rootProject.file("payloads/payloads.lock").inputStream().use { load(it) }
        }
        val manifest = helperManifest.readLines().associate { it.substringBefore(": ") to it.substringAfter(": ") }
        val efiPaths = listOf("EFI/BOOT/BOOTX64.EFI", "EFI/RUFUS/NTFS_X64.EFI")
        check(manifest["Ref"] == pins.getProperty("UEFI_NTFS_REF") &&
            manifest["Driver ref"] == pins.getProperty("EFIFS_REF") &&
            efiPaths.all { manifest[it].orEmpty().matches(Regex("[0-9a-f]{64}")) }
        ) {
            "UEFI:NTFS requires the pinned x64 bootloader and NTFS driver. Rebuild the payloads."
        }
        val requiredLicenseFiles = listOf(
            "THIRD_PARTY_NOTICES.txt",
            "uefi-ntfs-LICENSE.txt",
            "efifs-LICENSE.txt",
            "grub-COPYING.txt",
            "gnu-efi-LICENSE.txt",
            "gnu-efi-LICENSE-BSD-3-Clause.txt",
            "gnu-efi-LICENSE-GPL-2.0-or-later.txt",
            "gnu-efi-LICENSE-GPL-3.0-or-later.txt",
            "gnu-efi-LICENSE-LGPL-3.0-or-later.txt",
            "gnu-efi-LICENSE-edk2.txt",
            "gnu-efi-LICENSE-efilib.txt",
            "ntfs-3g-COPYING.txt",
            "ntfs-3g-COPYING.LIB.txt",
            "wimlib-COPYING.txt",
            "wimlib-COPYING.GPLv3.txt",
            "wimlib-COPYING.LGPL.txt",
            "7-Zip-JBinding-4Android-LICENSE.txt",
            "7-Zip-JBinding-4Android-7zip-License.txt",
            "7-Zip-JBinding-4Android-p7zip-COPYING.txt",
            "p7zip-DOC-License.txt",
            "p7zip-DOC-copying.txt",
            "p7zip-Lzham-LICENSE.txt",
            "FreeDOS-kernel-COPYING.txt",
            "FreeDOS-FreeCOM-license.txt",
            "FreeDOS-FDISK-LSM.txt",
        )
        val missingLicenseFiles = requiredLicenseFiles.filterNot { name ->
            payloadOut.resolve("assets/licenses/$name").isFile
        }
        check(missingLicenseFiles.isEmpty()) {
            "Payload packaging is enabled, but license files are missing: ${missingLicenseFiles.joinToString()}."
        }
        val noticesSource = rootProject.layout.projectDirectory.file("THIRD_PARTY_NOTICES.md").asFile
        val stagedNotices = payloadOut.resolve("assets/licenses/THIRD_PARTY_NOTICES.txt")
        check(noticesSource.isFile && stagedNotices.readBytes().contentEquals(noticesSource.readBytes())) {
            "Staged assets/licenses/THIRD_PARTY_NOTICES.txt does not match THIRD_PARTY_NOTICES.md. " +
                "Rerun scripts/payloads/stage-licenses.sh if the local source inputs are present, " +
                "or rerun the full staging script."
        }
    }
}

tasks.named("preBuild") {
    dependsOn("verifyPayloadStage", buildReadback)
}

tasks.configureEach {
    if (name.startsWith("extract") && name.endsWith("VersionControlInfo")) {
        enabled = false
    }
}
