import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val ciVersionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
val updateRepo = "trevorhough802/jarvis"
val pushTopic = "jarvis-b3115fd7a8eb894c26ec58e5"

// Speech-trained keyword spotter (third wake word detector). The library is ~58 MB, so it is
// downloaded at build time instead of being stored in the repo.
val sherpaVersion = "1.13.0"
val sherpaAar = file("libs/sherpa-onnx-$sherpaVersion.aar")
if (!sherpaAar.exists()) {
    sherpaAar.parentFile.mkdirs()
    val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar"
    logger.lifecycle("Downloading $url")
    URI(url).toURL().openStream().use { input -> sherpaAar.outputStream().use { input.copyTo(it) } }
}

android {
    namespace = "app.jarvis.assistant"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.jarvis.assistant"
        minSdk = 31
        targetSdk = 35
        versionCode = ciVersionCode
        versionName = "0.1.$ciVersionCode"
        // 64-bit ARM only (all modern phones, including the S22 Ultra); keeps the download small.
        ndk { abiFilters += "arm64-v8a" }
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        buildConfigField("String", "PUSH_TOPIC", "\"$pushTopic\"")
        // Set by CI so the app can show exactly which build it is.
        buildConfigField("String", "GIT_SHA", "\"${project.findProperty("gitSha") ?: "local"}\"")
        buildConfigField("String", "BUILD_TIME", "\"${project.findProperty("buildTime") ?: ""}\"")
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("JARVIS_KEYSTORE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("JARVIS_KEYSTORE_PASSWORD")
                keyAlias = "jarvis"
                keyPassword = System.getenv("JARVIS_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (System.getenv("JARVIS_KEYSTORE") != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources { noCompress += "onnx" }
    // onnxruntime-android and sherpa-onnx both ship libonnxruntime.so. The versions are pinned to
    // the identical ORT build (1.24.3): the native libraries require that exact symbol version.
    packaging { jniLibs { pickFirsts += "**/libonnxruntime.so" } }
    testOptions { unitTests.isReturnDefaultValues = true }
    sourceSets["main"].assets.srcDir("../remote")
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.04.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.24.3")
    implementation(files("libs/sherpa-onnx-$sherpaVersion.aar"))
    // Camera mode
    implementation("androidx.camera:camera-core:1.4.2")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    // Unpacks Jarvis's offline voice (a .tar.bz2 download) on the phone
    implementation("org.apache.commons:commons-compress:1.27.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // real org.json so unit tests can read the skills file
}
