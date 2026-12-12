import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.domrei.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.domrei.launcher"
        minSdk = 24
        // Fork: targetSdk 28 lets Horizon's prepare exec the JRE from app data (W^X blocks that at
        // 29+). Horizon's exporters need that runtime.
        targetSdk = 28
        versionCode = 1
        versionName = "1.0"

        // The bundled Horizon client and its preparer are arm64 only. Filtering here also keeps
        // the packaged APK from carrying x86/x86_64/armeabi copies of libc++/JNA/unpack200.
        ndk {
            abiFilters += "arm64-v8a"
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // A release build is the small install to try on device: R8 removes the unused
            // Compose/runtime classes from the 29 MiB of debug dex. Signed with the debug key so
            // it installs over the debug build during testing.
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    lint {
        // Fork: targetSdk 28 is required so Horizon's preparer can exec the bundled JRE from app
        // data (W^X blocks that from 29). This app is sideloaded, not a Play release.
        disable += "ExpiredTargetSdkVersion"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        jniLibs {
            // Compressed, not stored: the Android client is ~130 MiB stripped and deflate takes
            // it to ~50 MiB, which makes every device install/test cycle much smaller. targetSdk
            // 28 therefore extracts native libraries at install time (`extractNativeLibs=true`),
            // and the ELF itself is still linked with 16 KiB segments for 16 KiB-page devices.
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/*.version",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

dependencies {
    implementation(project(":skinview"))
        implementation(project(":Domrei-UI-Components"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation("org.tukaani:xz:1.9")
    implementation("org.apache.commons:commons-compress:1.26.1")
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
    testImplementation(libs.kotlinx.coroutines.android)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
}

// Stage Horizon's native client (`libmain.so`) into the app's jniLibs, so the `NativeActivity`
// in the manifest can load it. Point `-PhorizonDir=/path/to/horizon` (or set HORIZON_DIR) at a
// Horizon checkout whose `target/aarch64-linux-android/<variant>/libmain.so` exists; the task is a
// no-op when it is absent, so the launcher still builds without Horizon checked out.
val horizonDir: String? =
    (findProperty("horizonDir") as String?) ?: System.getenv("HORIZON_DIR")
// Prefer an optimized client when the checkout has one: an unoptimized `debug` libmain starts the
// game several times slower and uses much more memory. `-PhorizonVariant=` still forces a choice.
val horizonVariant: String =
    (findProperty("horizonVariant") as String?)
        ?: horizonDir?.let { dir ->
            listOf("small", "fast", "release", "debug").firstOrNull { variant ->
                file("$dir/target/aarch64-linux-android/$variant/libmain.so").isFile
            }
        }
        ?: "debug"

val stageHorizonNativeLib = tasks.register<Copy>("stageHorizonNativeLib") {
    val source = horizonDir?.let { file("$it/target/aarch64-linux-android/$horizonVariant/libmain.so") }
    onlyIf { source?.isFile == true }
    if (source != null) {
        from(source)
        into(layout.projectDirectory.dir("src/main/jniLibs/arm64-v8a"))
    }
}
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(stageHorizonNativeLib)
}

// Stage the preparer's *root* (`horizon-prepare` reads `research-lock.json` and the exporter Java
// sources from here) as a single asset zip. `HorizonLauncher` extracts it beside the app's files,
// where the client's in-process preparation reads it. Shares the `horizonDir` property; no-op when
// it is unset or the root files are absent.
val stageHorizonRoot = tasks.register<Zip>("stageHorizonRoot") {
    val dir = horizonDir?.let { file(it) }
    onlyIf { dir != null && file(dir).resolve("research-lock.json").isFile }
    if (dir != null) {
        from(dir.resolve("research-lock.json"))
        from(dir.resolve("mods/horizon/src/test/java/dev/horizonlab/parity")) {
            into("mods/horizon/src/test/java/dev/horizonlab/parity")
        }
        val exporters = dir.resolve("exporters")
        if (exporters.isDirectory) {
            from(exporters) { into("exporters") }
        }
        // Extra preparer-root files kept in the Horizon checkout (e.g. the pinned 26.3 manifest).
        val extra = dir.resolve("packaging/android/prepare-root-extra")
        if (extra.isDirectory) {
            from(extra)
        }
        archiveFileName.set("horizon-root.zip")
        destinationDirectory.set(layout.projectDirectory.dir("src/main/assets"))
    }
}
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(stageHorizonRoot)
}
