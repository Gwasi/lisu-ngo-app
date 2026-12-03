// Imported because inside the `android` block the name `java` is the project's Java extension,
// not the java package, so `java.util.Properties` does not resolve there.
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Release signing is optional on purpose. The keystore lives outside the repository; when it is
// absent the release build still compiles, and the debug build -- which is signed with the
// Android debug key -- is what goes onto the emulator. A missing keystore should not look like
// a broken app.
val signingProperties = rootProject.file("keystore.properties")

android {
    namespace = "dev.siga.lisuapp"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.siga.lisuapp"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        // Mirrors the iOS stamp: the build id written by android/stamp_build.sh.
        versionName = "1.0"
        val build = rootProject.file("build_number.txt").takeIf { it.exists() }?.readText()?.trim()
        if (build != null) versionName = build

        // ONNX Runtime ships a native library per ABI. arm64 covers real phones and the ARM64
        // emulator on this Mac; x86_64 covers an Intel emulator. Leaving every ABI in would
        // add tens of megabytes for architectures nobody runs.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    if (signingProperties.exists()) {
        val properties = Properties().apply {
            signingProperties.inputStream().use { load(it) }
        }
        signingConfigs {
            create("release") {
                storeFile = properties.getProperty("storeFile")?.let { rootProject.file(it) }
                storePassword = properties.getProperty("storePassword")
                keyAlias = properties.getProperty("keyAlias")
                keyPassword = properties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    androidResources {
        // `ignoreAssetsPattern` *excludes* matches from the package, so it has to list the junk
        // files a folder tends to carry, not the model. Listing the graphs here silently shipped
        // an app with no model inside it.
        ignoreAssetsPattern = ".DS_Store:Thumbs.db:desktop.ini"
        // Dense weights deflate badly and cost a full inflate when the app copies them out on
        // first launch; carrying them uncompressed makes that copy a straight file write.
        noCompress += "onnx"
    }

    compileOptions {
        // Without this Java compiles for 1.8 while Kotlin compiles for 17, and the build stops
        // before it compiles anything.
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":lisukit"))

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    // The iOS screens use icons -- camera, photo library, copy, keyboard -- and the core icon set
    // carries 43 of them, none of those. The extended set is compile-time only: R8 keeps the icons
    // the screens actually draw.
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.4")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // The ByT5 weights, running on the CPU. Version pinned: quantized graphs are sensitive to
    // how the runtime fuses operators, and an upgrade that changes fusion changes the output.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.19.2")

    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    // Bundled recognizer, so scanning works with no Play Services download and offline.
    implementation("com.google.mlkit:text-recognition:16.0.0")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
