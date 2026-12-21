import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("io.github.takahirom.roborazzi")
}

val appVersion = "1.0.1"          // исправление: yt-dlp в сжатой сборке
val appVersionCode = 10

val signing = Properties().apply {
    val f = rootProject.file("build-tools/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseKey = signing.getProperty("storePassword") != null

android {
    namespace = "com.radiofill.dl"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.radiofill.dl"
        minSdk = 28
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        vectorDrawables.useSupportLibrary = true
        // yt-dlp (Python + QuickJS) — нативные библиотеки; только ARM: это все телефоны на Android 9+
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("build-tools/" + signing.getProperty("storeFile", "radiofill_release.jks"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (hasReleaseKey) "release" else "debug")
        }
        debug {
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName(if (hasReleaseKey) "release" else "debug")
        }
    }

    splits {
        abi { isEnable = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true      // NewPipeExtractor использует java.nio/java.time на Android 9–12
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.kotlin_module", "DebugProbesKt.bin", "/META-INF/DEPENDENCIES", "/META-INF/LICENSE*", "/META-INF/NOTICE*")
        // youtubedl-android запускает Python из папки нативных библиотек — их нужно распаковывать при установке
        jniLibs.useLegacyPackaging = true
    }
    androidResources {
        localeFilters += listOf("ru", "en")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.maxHeapSize = "1200m"; it.systemProperty("robolectric.logging", "stdout") }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-process:2.11.1")

    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    // запасной способ получить звук: yt-dlp (+ QuickJS для подписей YouTube), обновляется без новой версии приложения
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    // перекодирование записей в MP3 320 / FLAC / Opus (форк ffmpeg-kit; только arm64-v8a и x86_64)
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-audio:8.1.9")
    implementation("sh.calvin.reorderable:reorderable:3.1.0")      // перетаскивание в «Очереди» и плейлистах
    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")               // настоящий org.json для тестов разбора YouTube без Robolectric
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.media3:media3-test-utils:1.11.1")
    testImplementation("androidx.media3:media3-test-utils-robolectric:1.11.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.80.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.80.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-junit-rule:1.80.0")
}

// ---------------------------------------------------------------------------------------------------------------------
// Проверка после R8 (сжатие кода release). Тесты идут на несжатой сборке и такие ошибки не ловят: если R8 уберёт или
// переименует то, что библиотеки находят по имени (рефлексия, native-код), приложение собирается, но функция ломается
// только на телефоне. Так было с yt-dlp в 1.0.0 («yt-dlp init: a31»). Сборка release падает, если нарушено правило.
val checkReleaseKeeps by tasks.registering {
    group = "verification"
    description = "Проверяет, что R8 не убрал классы, нужные через рефлексию и native-код"
    val mappingDir = layout.buildDirectory.dir("outputs/mapping/release").get().asFile
    doLast {
        val usage = File(mappingDir, "usage.txt").readLines()
        val mapping = File(mappingDir, "mapping.txt").readLines()
        // что R8 удалил: класс целиком (строка без двоеточия) или отдельные члены (под строкой «класс:»)
        val removedClasses = HashSet<String>()
        val removedMembers = HashMap<String, MutableList<String>>()
        var cur: String? = null
        for (l in usage) {
            if (l.isBlank()) continue
            if (!l.startsWith(" ")) {
                if (l.endsWith(":")) { cur = l.dropLast(1); removedMembers.getOrPut(cur) { mutableListOf() } } else { removedClasses += l.trim(); cur = null }
            } else cur?.let { removedMembers.getValue(it) += l.trim() }
        }
        val renamed = mapping.filter { !it.startsWith(" ") && it.contains(" -> ") }.associate { l ->
            val (from, to) = l.removeSuffix(":").split(" -> ")
            from to to
        }
        val problems = mutableListOf<String>()
        // 1) commons-compress создаёт эти классы через Class.newInstance() (распаковка Python для yt-dlp)
        val zipFields = listOf(
            "AsiExtraField", "X5455_ExtendedTimestamp", "X7875_NewUnix", "JarMarker", "UnicodePathExtraField",
            "UnicodeCommentExtraField", "Zip64ExtendedInformationExtraField", "X000A_NTFS", "X0014_X509Certificates",
            "X0015_CertificateIdForFile", "X0016_CertificateIdForCentralDirectory", "X0017_StrongEncryptionHeader",
            "X0019_EncryptionRecipientCertificateList",
        ).map { "org.apache.commons.compress.archivers.zip.$it" }
        for (c in zipFields) {
            if (c in removedClasses) problems += "$c удалён целиком"
            if (removedMembers[c].orEmpty().any { it.endsWith("<init>()") }) problems += "$c: удалён конструктор без параметров"
        }
        // 2) имена, по которым находят native-код и yt-dlp
        for (c in listOf(
            "com.yausername.youtubedl_android.YoutubeDL", "com.yausername.youtubedl_common.utils.ZipUtils",
            "com.arthenica.ffmpegkit.FFmpegKitConfig", "com.arthenica.ffmpegkit.AbiDetect",
            "org.apache.commons.compress.archivers.zip.ExtraFieldUtils",
        )) {
            val to = renamed[c]
            if (to == null) problems += "$c отсутствует в сборке" else if (to != c) problems += "$c переименован в $to"
        }
        if (problems.isNotEmpty()) throw GradleException("R8 сломал то, что нужно через рефлексию/native:\n  " + problems.joinToString("\n  "))
        logger.lifecycle("checkReleaseKeeps: OK (${zipFields.size} классов ZIP, 5 имён)")
    }
}
tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(checkReleaseKeeps) }
checkReleaseKeeps.configure { mustRunAfter("assembleRelease") }
