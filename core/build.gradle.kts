plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The default library ships neither the model files nor the ONNX Runtime AAR.
val canonMatch = providers.gradleProperty("canonMatch").orNull == "true"

// The app's body as one library: the design system, the library and the print
// desk, the camera and the monitor, the built-in plugins, and the agent's maid.
// The `app` module is the shell that packages it; a plugin loaded from an APK
// compiles against this module's public classes.
android {
    namespace = "com.spektra.latent"
    compileSdk = 35
    ndkVersion = "27.2.12479018" // Use the engine's toolchain to strip packaged native libraries.

    defaultConfig {
        minSdk = 26
        manifestPlaceholders["legacyReadMaxSdk"] = 32
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Match the photo app in instrumentation. Falling back to minSdk (26) puts Android's
    // old-target warning above the Activity and prevents keyboard / accessibility tests.
    testOptions { targetSdk = 35 }

    // Lifecycle tests launch the same shell activity used by the app. The
    // library test APK needs its source and manifest entry explicitly.
    sourceSets.named("androidTest") { java.srcDir(rootProject.file("app/src/main/java")) }

    sourceSets.named("main") {
        java.srcDir(if (canonMatch) "src/canonMatch/java" else "src/noCanonMatch/java")
    }
    if (canonMatch) {
        val models = rootProject.file("dist/ColorMatchNext/onnx")
        val files = listOf("embedding.onnx", "canonicalizer.onnx", "restyler.onnx",
            "manifest.json", "LICENSE.txt", "NOTICE.txt")
        files.forEach { require(models.resolve(it).isFile) { "Missing CanonCGT asset: $models/$it" } }
        val assetsDir = layout.buildDirectory.dir("generated/canonMatchAssets")
        val prepareCanonMatchAssets = tasks.register<Sync>("prepareCanonMatchAssets") {
            from(models) { include(files); into("canoncgt") }
            into(assetsDir)
        }
        tasks.named("preBuild") { dependsOn(prepareCanonMatchAssets) }
        sourceSets.named("main") {
            assets.srcDir(assetsDir)
            // The Android AAR omits the license and notices. Keep these in sync with ORT below.
            assets.srcDir("src/canonMatch/data")
        }
        androidResources.noCompress += "onnx"
        // Synthetic PyTorch goldens are test-only, never shipped with the app.
        sourceSets.named("androidTest") {
            assets.srcDir(rootProject.file(providers.gradleProperty("canonFixtures").getOrElse("build/next/phase2/onnx-fixtures")))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        // a library has no version of its own: AppInfo reads the one of the installed package
        buildConfig = false
    }
}

dependencies {
    if (canonMatch) implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    api(project(":engine"))
    implementation(project(":agent"))
    implementation(project(":mcp"))
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("io.noties.markwon:ext-strikethrough:4.6.2")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.10")

    api(platform("androidx.compose:compose-bom:2024.09.03"))
    api("androidx.compose.ui:ui")
    api("androidx.compose.foundation:foundation")
    api("androidx.compose.animation:animation")
    api("androidx.activity:activity-compose:1.9.2")
    api("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    api("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    api("androidx.core:core-ktx:1.13.1")
    api("androidx.exifinterface:exifinterface:1.3.7")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // the camera: CameraX carries the per-device workarounds; the film look goes in through its effect interface
    val camerax = "1.5.3"
    api("androidx.camera:camera-core:$camerax")
    api("androidx.camera:camera-camera2:$camerax")
    api("androidx.camera:camera-lifecycle:$camerax")
    api("androidx.camera:camera-video:$camerax")
    api("androidx.camera:camera-view:$camerax")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
}
