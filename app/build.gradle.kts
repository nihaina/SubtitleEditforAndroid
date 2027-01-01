import groovy.json.JsonSlurper
import com.android.build.api.variant.FilterConfiguration
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun registerApkExport(
    variantName: String,
    outputPath: String,
    artifactSuffix: String = "",
    arm64Only: Boolean = false
) {
    val taskName = "export${variantName.replaceFirstChar { it.uppercase() }}Apks"
    val exportTask = tasks.register(taskName) {
        doLast {
            val outputDir = layout.buildDirectory.dir("outputs/apk/$outputPath").get().asFile
            val metadataFile = outputDir.resolve("output-metadata.json")
            if (!metadataFile.isFile) {
                logger.lifecycle("未找到 $variantName APK 元数据，跳过导出")
                return@doLast
            }

            val metadata = JsonSlurper().parse(metadataFile) as Map<*, *>
            val elements = metadata["elements"] as? List<*> ?: return@doLast
            val versionName = android.defaultConfig.versionName ?: "unknown"
            val exportDir = outputDir.resolve("export").apply { mkdirs() }

            elements.forEach { element ->
                val item = element as? Map<*, *> ?: return@forEach
                val sourceName = item["outputFile"] as? String ?: return@forEach
                val filters = item["filters"] as? List<*>
                val architecture = filters
                    ?.mapNotNull { (it as? Map<*, *>)?.get("value") as? String }
                    ?.firstOrNull()
                    ?: "universal"
                if (arm64Only && architecture != "arm64-v8a") return@forEach
                val source = outputDir.resolve(sourceName)
                if (source.isFile) {
                    val suffix = artifactSuffix.takeIf { it.isNotBlank() }?.let { "-$it" } ?: ""
                    source.copyTo(
                        exportDir.resolve("TsumugiSub-release-$versionName-$architecture$suffix.apk"),
                        overwrite = true
                    )
                }
            }
            logger.lifecycle("已导出 $variantName APK：${exportDir.absolutePath}")
        }
    }
    tasks.matching {
        it.name == "assemble${variantName.replaceFirstChar { char -> char.uppercase() }}"
    }.configureEach {
        finalizedBy(exportTask)
    }
}

registerApkExport("standardDebug", "standard/debug")
registerApkExport("qnnDebug", "qnn/debug", artifactSuffix = "qnn", arm64Only = true)
registerApkExport("standardRelease", "standard/release")
registerApkExport("qnnRelease", "qnn/release", artifactSuffix = "qnn", arm64Only = true)

// ApkFlinger compresses the large QNN libraries in parallel. Keep that peak
// clear of the standard release's R8, lint and APK splits when building both.
tasks.matching { it.name == "packageQnnRelease" }.configureEach {
    mustRunAfter("packageStandardRelease")
}

val liteRtLm = "com.google.ai.edge.litertlm:litertlm-android:0.21.0"

// The AARs publish their notices alongside classes.jar, outside Android's merged assets.
fun packagedNotices(coordinate: String) = configurations.detachedConfiguration(
    dependencies.create("$coordinate@aar")
).elements.map { archives -> zipTree(archives.single().asFile) }

val liteRtLmNotices = packagedNotices(liteRtLm)
// LiteRT's API, YNNPACK and GPU AARs carry identical notices.
val liteRtNotices = packagedNotices("com.google.ai.edge.litert:litert-api:2.5.0")

// One shared HTP runtime for sherpa-onnx, Fun-ASR and LiteRT-LM in the arm64 edition.
val qualcommDispatch = "com.google.ai.edge.litert:litert-npu-runtime-qualcomm:2.5.0"
val qnnRuntime = "com.qualcomm.qti:qnn-runtime:2.53.0"
val dispatchNotices = packagedNotices(qualcommDispatch)
val qnnNotices = packagedNotices(qnnRuntime)
val qnnNoticesDir = layout.buildDirectory.dir("generated/qnnNotices")
val generateQnnNotices = tasks.register<Sync>("generateQnnNotices") {
    from(dispatchNotices) {
        include("LICENSE", "THIRD_PARTY_NOTICE.txt")
        into("licenses/litert-qualcomm")
    }
    from(qnnNotices) {
        include("LICENSE.pdf", "NOTICE.txt")
        into("licenses/qnn")
    }
    into(qnnNoticesDir)
}

val archiveLicenseAssetsDir = layout.buildDirectory.dir("generated/archiveLicenseAssets")
val generateArchiveLicenseAssets by tasks.registering(Sync::class) {
    from(liteRtLmNotices) {
        include("LICENSE", "THIRD_PARTY_NOTICE.txt")
        into("licenses/litertlm")
    }
    from(liteRtNotices) {
        include("LICENSE", "THIRD_PARTY_NOTICE.txt")
        into("licenses/litert")
    }
    from("src/main/cpp/third_party/onnxruntime/LICENSE") {
        into("licenses")
        rename { "onnxruntime-LICENSE.txt" }
    }
    from("src/main/cpp/third_party/7zip/7zip-LICENSE.txt") {
        into("licenses")
    }
    from(rootProject.file("native/qwen-tokenizer/assets/NAGISA_LICENSE.txt")) {
        into("licenses")
    }
    from(rootProject.file("native/chardet4j/LICENSE-2.0.txt")) {
        into("licenses")
        rename { "chardet4j-LICENSE-2.0.txt" }
    }
    from(rootProject.file("THIRD_PARTY_NOTICES.md")) {
        into("licenses")
    }
    from(rootProject.file("LICENSE")) {
        into("licenses")
        rename { "GPL-3.0.txt" }
    }
    from(rootProject.file("native/mpv/mpv-android-LICENSE.txt")) {
        into("licenses")
    }
    from("src/main/cpp/third_party/taglib/COPYING.LGPL") {
        into("licenses")
        rename { "TagLib-COPYING.LGPL.txt" }
    }
    from("src/main/cpp/third_party/taglib/COPYING.MPL") {
        into("licenses")
        rename { "TagLib-COPYING.MPL.txt" }
    }
    from("src/main/cpp/third_party/taglib/3rdparty/utfcpp/LICENSE") {
        into("licenses")
        rename { "utfcpp-LICENSE.txt" }
    }
    from("src/main/cpp/third_party/asr/kaldi-native-fbank/LICENSE") {
        into("licenses")
        rename { "kaldi-native-fbank-LICENSE.txt" }
    }
    from("src/main/cpp/third_party/asr/kissfft") {
        include("COPYING", "LICENSES/**")
        into("licenses/kissfft")
    }
    into(archiveLicenseAssetsDir)
}

val signingPropertiesFile = File(System.getProperty("user.home"), ".android/TsumugiSub/signing.properties")

android {
    namespace = "com.subtitleedit"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.TusmugiSub"
        minSdk = 27
        targetSdk = 34
        versionCode = 21
        versionName = "1.3.1"

        ndk {
            // LiteRT-LM supplies the 64-bit Gemma 4 runtime. The existing
            // 32-bit APK variants remain buildable without local LLM support.
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        externalNativeBuild {
            cmake {
                targets("subtitleedit_7zip", "subtitleedit_mpv_probe", "subtitleedit_tags", "subtitleedit_funasr", "subtitleedit_speech")
                // Keep native inference optimized for both debug and release.
                arguments(
                    "-DANDROID_STL=c++_static",
                    "-DCMAKE_BUILD_TYPE=Release",
                )
            }
        }
    }

    val releaseSigning = signingPropertiesFile.takeIf { it.isFile }?.let { configFile ->
        val properties = Properties().apply {
            configFile.reader(Charsets.UTF_8).use { load(it) }
        }
        // Existing GitHub APKs use the original development machine's debug key.
        if (properties.getProperty("useDebugSigning").toBoolean()) {
            return@let signingConfigs.getByName("debug")
        }

        fun required(name: String): String =
            properties.getProperty(name)?.takeIf { it.isNotBlank() }
                ?: throw GradleException("Missing $name in $configFile")

        signingConfigs.create("release") {
            storeFile = configFile.parentFile.resolve(required("storeFile"))
            storeType = "PKCS12"
            storePassword = required("storePassword")
            keyAlias = required("keyAlias")
            keyPassword = storePassword
        }
    }

    buildTypes {
        debug {
            // Keep instrumentation installs and their data separate from normal APKs.
            if (providers.gradleProperty("ciDeviceTests").orNull == "true") {
                applicationIdSuffix = ".ci"
            }
        }
        release {
            signingConfig = releaseSigning
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
        viewBinding = true
        compose = true
        aidl = true
    }

    sourceSets.getByName("main").assets.srcDir(archiveLicenseAssetsDir.get().asFile)

    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }

    packaging {
        // Allow ART to map DEX directly from the APK on cold starts.
        dex {
            useLegacyPackaging = false
        }
        jniLibs {
            // Keep native libraries uncompressed in the APK.
            useLegacyPackaging = false
            // LiteRT-LM has no 32-bit engine. Omit the companion AAR libraries on these splits.
            excludes += setOf(
                "**/armeabi-v7a/libLiteRt.so", "**/armeabi-v7a/libLiteRtClGlAccelerator.so",
                "**/armeabi-v7a/liblitert_jni.so",
            )
            keepDebugSymbols += setOf("**/libQnn*.so")
            // AOT Gemma only needs Dispatch. ASR also uses HTP Prepare for local compilation.
            excludes += setOf("**/libQnnDsp*.so", "**/libQnnGpu.so", "**/libLiteRtCompilerPlugin_Qualcomm.so")
            // The JNI bridge links directly to ONNX Runtime on every supported ABI.
            excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
            // sherpa-onnx and the standalone demixing runtime both provide ORT/libc++.
            // Keep a single copy in the APK; the demixing code remains isolated at API level.
            pickFirsts += setOf("**/libonnxruntime.so", "**/libc++_shared.so")
        }
    }

    flavorDimensions += "qnnRuntime"
    productFlavors {
        create("standard") {
            dimension = "qnnRuntime"
        }
        create("qnn") {
            dimension = "qnnRuntime"
        }
    }
    sourceSets.getByName("qnn").assets.srcDir(qnnNoticesDir.get().asFile)

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

androidComponents {
    onVariants(selector().withFlavor("qnnRuntime", "qnn")) { variant ->
        variant.lifecycleTasks.registerPreBuild(generateQnnNotices)
        // LiteRT discovers Dispatch by scanning a real directory. Let the package
        // manager extract the shared libraries once, including the HTP skeletons.
        variant.packaging.jniLibs.useLegacyPackaging.set(true)
        variant.packaging.jniLibs.useLegacyPackagingFromBundle.set(true)
        variant.outputs.forEach { output ->
            val isArm64 = output.filters.any { filter ->
                filter.filterType == FilterConfiguration.FilterType.ABI &&
                    filter.identifier == "arm64-v8a"
            }
            output.enabled.set(isArm64)
        }
    }
}

tasks.named("preBuild").configure {
    dependsOn(generateArchiveLicenseAssets)
}

dependencies {
    // Compact ICU-derived automatic charset detection for subtitle files.
    implementation("com.sigpwned:chardet4j:78.1.0")
    implementation("org.jsoup:jsoup:1.21.2")

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    androidTestImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0")
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.viewpager:viewpager:1.0.0")
    implementation("androidx.biometric:biometric:1.1.0")

    // Chat history storage
    implementation("androidx.room:room-runtime:2.6.1")
    annotationProcessor("androidx.room:room-compiler:2.6.1")

    // DocumentFile - for file operations in selected directories
    implementation("androidx.documentfile:documentfile:1.0.1")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    // LiteRT-LM Gemma 4 runtime used by the local model backend.
    implementation(liteRtLm)
    add("qnnImplementation", "$qualcommDispatch@aar")
    add("qnnImplementation", "$qnnRuntime@aar")
    implementation("com.google.mlkit:language-id:17.0.6")

    // FFmpegKitNext is built locally because upstream does not publish Android artifacts.
    implementation("com.arthenica:ffmpeg-kit-next:8.1.0-mpv5")
    implementation("com.subtitleedit.native:mpv-android-runtime:0.41.0-ffmpeg8.1.2-9")

    // OkHttp
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Standalone ONNX Runtime Java API for HTDemucs vocal separation.
    // Match the ONNX Runtime shared library already shipped with sherpa-onnx.
    implementation(files("libs/onnxruntime-java-1.28.2.jar"))

    // sherpa-onnx for Whisper speech recognition
    // Kotlin API 源码已集成到 app/src/main/java/com/k2fsa/sherpa/onnx/
    // Native 库已放置到 app/src/main/jniLibs/
    // 无需额外依赖配置

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation("androidx.test:core-ktx:1.5.0")
}
