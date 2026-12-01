plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// The Model Context Protocol, as this app speaks it: one server for every
// plugin's tools, resources and prompts, reached from the agent in the app
// without leaving the process and from an agent outside over Streamable HTTP.
// It serves the revision of 2026-07-28 and, to clients that still open with an
// `initialize` request, the ones before it.
android {
    namespace = "com.spektra.latent.mcp"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = false
    }
}

dependencies {
    api(project(":plugin-api"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
}
