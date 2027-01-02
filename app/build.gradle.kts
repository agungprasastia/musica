import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.music.musica"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.music.musica"
        minSdk = 26
        targetSdk = 37
        versionCode = 6
        versionName = "1.3.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        val ksPath = providers.gradleProperty("RELEASE_KEYSTORE_PATH")
            .orElse(providers.environmentVariable("RELEASE_KEYSTORE_PATH"))
            .orNull
        val ksPassword = providers.gradleProperty("RELEASE_KEYSTORE_PASSWORD")
            .orElse(providers.environmentVariable("RELEASE_KEYSTORE_PASSWORD"))
            .orNull
        val keyAliasValue = providers.gradleProperty("RELEASE_KEY_ALIAS")
            .orElse(providers.environmentVariable("RELEASE_KEY_ALIAS"))
            .orNull
        val keyPasswordValue = providers.gradleProperty("RELEASE_KEY_PASSWORD")
            .orElse(providers.environmentVariable("RELEASE_KEY_PASSWORD"))
            .orNull
        if (!ksPath.isNullOrBlank() &&
            !ksPassword.isNullOrBlank() &&
            !keyAliasValue.isNullOrBlank() &&
            !keyPasswordValue.isNullOrBlank() &&
            file(ksPath).isFile
        ) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = ksPassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        val isCi = providers.environmentVariable("CI")
            .map { it.equals("true", ignoreCase = true) }
            .getOrElse(false)
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Ship ARM ABIs only in release APKs (~1.77 MB saved by dropping desktop x86/x86_64 .so);
            // keep debug unfiltered so x86_64 emulator instrumentation tests continue working in CI.
            ndk {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            }
            // Never fall back to debug signing on CI; allow local developer `./gradlew installRelease`
            // testing when no release keystore is configured locally.
            signingConfig = signingConfigs.findByName("release")
                ?: if (!isCi) signingConfigs.getByName("debug") else null
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "src/main/keepRules/rules.keep",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
            )
        }
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

/**
 * Strips org.schabi.newpipe.extractor.utils.Utils.class (and nested siblings) from the upstream
 * NewPipeExtractor jar so Musica's API-1-safe vendored Utils.java is the single definition
 * reaching D8/R8 dex merging in release builds. Configuration-cache safe and incremental.
 */
abstract class StripNewPipeUtilsJarTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val inputJars: ConfigurableFileCollection

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    @TaskAction
    fun strip() {
        val out = outputJar.get().asFile
        out.parentFile?.mkdirs()
        val seenEntries = HashSet<String>()
        ZipOutputStream(out.outputStream().buffered()).use { zos ->
            inputJars.files.sortedBy { it.name }.forEach { jarFile ->
                ZipInputStream(jarFile.inputStream().buffered()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        val isExcluded = name == "org/schabi/newpipe/extractor/utils/Utils.class" ||
                            (name.startsWith("org/schabi/newpipe/extractor/utils/Utils$") && name.endsWith(".class"))
                        if (!isExcluded && seenEntries.add(name)) {
                            val copy = ZipEntry(name)
                            if (entry.time != -1L) copy.time = entry.time
                            zos.putNextEntry(copy)
                            if (!entry.isDirectory) {
                                zis.copyTo(zos)
                            }
                            zos.closeEntry()
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
        }
    }
}

val newPipeExtractorRaw = configurations.create("newPipeExtractorRaw") {
    isTransitive = false
    isCanBeConsumed = false
}

val jitPackPinnedArtifacts = configurations.create("jitPackPinnedArtifacts") {
    isTransitive = false
    isCanBeConsumed = false
}

/**
 * Verifies SHA-256 digests of every JitPack-sourced extraction artifact against the checked-in
 * `gradle/jitpack-checksums.sha256` manifest. Fails the build on any missing entry or digest mismatch.
 */
abstract class VerifyJitPackChecksumsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val artifactFiles: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val checksumManifest: RegularFileProperty

    @get:OutputFile
    abstract val verificationStamp: RegularFileProperty

    @TaskAction
    fun verify() {
        val manifestFile = checksumManifest.get().asFile
        if (!manifestFile.isFile) {
            throw GradleException("Missing JitPack checksum manifest: ${manifestFile.absolutePath}")
        }
        val expected = linkedMapOf<String, String>()
        manifestFile.readLines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val idx = line.indexOf('=')
            if (idx <= 0) {
                throw GradleException("Malformed line in ${manifestFile.name}: '$line'")
            }
            expected[line.substring(0, idx).trim()] = line.substring(idx + 1).trim().lowercase()
        }

        val resolvedFiles = artifactFiles.files.sortedBy { it.name }
        if (resolvedFiles.size != expected.size) {
            throw GradleException(
                "JitPack artifact count mismatch: expected ${expected.size} (${expected.keys}), " +
                    "resolved ${resolvedFiles.size} (${resolvedFiles.map { it.name }})",
            )
        }

        val digestLines = mutableListOf<String>()
        resolvedFiles.forEach { file ->
            val expectedHash = expected[file.name]
                ?: throw GradleException("Unpinned JitPack artifact '${file.name}'. Add its verified SHA-256 to gradle/jitpack-checksums.sha256.")
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    digest.update(buf, 0, read)
                }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (actualHash != expectedHash) {
                throw GradleException(
                    "SHA-256 mismatch for JitPack artifact '${file.name}': " +
                        "expected $expectedHash, got $actualHash",
                )
            }
            digestLines += "${file.name}=$actualHash"
        }

        val stamp = verificationStamp.get().asFile
        stamp.parentFile?.mkdirs()
        stamp.writeText(digestLines.joinToString("\n") + "\n")
    }
}

val verifyJitPackChecksums = tasks.register<VerifyJitPackChecksumsTask>("verifyJitPackChecksums") {
    artifactFiles.from(jitPackPinnedArtifacts)
    checksumManifest.set(rootProject.layout.projectDirectory.file("gradle/jitpack-checksums.sha256"))
    verificationStamp.set(layout.buildDirectory.file("verification/jitpack-checksums.verified"))
}

val stripNewPipeExtractorUtils = tasks.register<StripNewPipeUtilsJarTask>("stripNewPipeExtractorUtils") {
    dependsOn(verifyJitPackChecksums)
    inputJars.from(newPipeExtractorRaw)
    outputJar.set(layout.buildDirectory.file("stripped-libs/NewPipeExtractor-v0.26.3-noutils.jar"))
}

tasks.named("preBuild") {
    dependsOn(verifyJitPackChecksums)
}

tasks.named("check") {
    dependsOn(verifyJitPackChecksums)
}

dependencies {
    // Compose & AndroidX
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.palette.ktx)
    implementation(libs.androidx.datastore.preferences)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Media3 / ExoPlayer
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.database)
    implementation(libs.kotlinx.coroutines.guava)

    // Networking & Serialization (ContentNegotiation + kotlinx-json are required by InnerTubeX PlayerBody requests)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jsoup)

    // YouTube Extraction (all JitPack artifacts are SHA-256 pinned in gradle/jitpack-checksums.sha256)
    jitPackPinnedArtifacts(libs.innertubex.android)
    jitPackPinnedArtifacts(libs.newpipe.extractor)
    jitPackPinnedArtifacts(libs.newpipe.nanojson)
    newPipeExtractorRaw(libs.newpipe.extractor)
    implementation(libs.innertubex.android)
    implementation(files(stripNewPipeExtractorUtils.flatMap { it.outputJar }))
    implementation(libs.newpipe.nanojson)
    implementation(libs.jsr305)
    implementation(libs.protobuf.javalite)
    implementation(libs.rhino)
    implementation(libs.quickjs.android)

    // Images & Frosted Glass
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.haze)
    implementation(libs.haze.blur)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
