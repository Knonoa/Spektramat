import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Keep signing credentials outside the checkout. An unsigned release remains
// buildable from source when no private signing configuration is supplied.
val releaseSigning = Properties().apply {
    val config = providers.environmentVariable("SPEKTRAMAT_SIGNING_PROPERTIES").orNull
        ?: "${System.getProperty("user.home")}/.android/spektramat-release/signing.properties"
    val source = file(config)
    if (source.isFile) source.inputStream().use { load(it) }
}

// The shell: the package, the launcher activity, and the application class
// that starts the plugin host. Everything the app does is a plugin in `core`
// or in a separate plugin app connected through Android IPC.
// The normal app embeds DSH. Source-only builds can skip the generated images
// explicitly (for example, when building on a machine without the SDK cache).
val filinRuntimeDir = if (providers.gradleProperty("filinWithoutRuntime").orNull == "true") null
    else rootProject.file(providers.gradleProperty("filinRuntimeDir").orElse("build/filin-runtime").get())
val filinAbis = providers.gradleProperty("filinRuntimeAbi").orNull?.let { listOf(it) } ?: listOf("arm64-v8a", "x86_64")
if (filinRuntimeDir != null) {
    filinAbis.forEach { abi ->
        require(abi in setOf("arm64-v8a", "x86_64")) { "Unsupported Filin runtime ABI: $abi" }
        val bundle = filinRuntimeDir.resolve(abi)
        require(bundle.resolve("assets/runtime/manifest.json").isFile &&
            bundle.resolve("jniLibs/$abi/libproot.so").isFile) {
            "Filin runtime assets are missing: $bundle. See docs/filin-ubuntu.zh-CN.md."
        }
    }
}

android {
    namespace = "com.spektra.latent.app"
    compileSdk = 35
    ndkVersion = "27.2.12479018" // Use the engine's toolchain to strip packaged native libraries.

    defaultConfig {
        applicationId = "com.spektra.latent"
        minSdk = 26
        targetSdk = if (filinRuntimeDir == null) 35 else 28
        manifestPlaceholders["legacyReadMaxSdk"] = if (filinRuntimeDir == null) 32 else 99
        versionCode = 7
        versionName = "0.1.0-preview.6"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += if (filinRuntimeDir == null) listOf("arm64-v8a", "x86_64") else filinAbis
        }
    }

    if (filinRuntimeDir != null) {
        val generatedAssets = layout.buildDirectory.dir("generated/filin-assets")
        val prepareFilinAssets = tasks.register<Sync>("prepareFilinAssets") {
            into(generatedAssets)
            filinAbis.forEach { abi ->
                from(filinRuntimeDir.resolve("$abi/assets/runtime")) { into("runtime/$abi") }
            }
        }
        tasks.named("preBuild") { dependsOn(prepareFilinAssets) }
        sourceSets.named("main") {
            assets.srcDir(generatedAssets)
            filinAbis.forEach { abi -> jniLibs.srcDir(filinRuntimeDir.resolve("$abi/jniLibs")) }
        }
        androidResources.noCompress += listOf("xz", "gz")
    }

    signingConfigs {
        if (releaseSigning.isNotEmpty()) {
            create("release") {
                storeFile = file(releaseSigning.getProperty("storeFile"))
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = filinRuntimeDir != null
        }
        resources {
            excludes += listOf("/META-INF/{AL2.0,LGPL2.1}")
        }
    }
}

dependencies {
    implementation(project(":core"))
}
