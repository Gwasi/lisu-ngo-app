// Two modules, mirroring the iOS split the repo already uses.
//
// `:lisukit` is plain Kotlin with no Android dependency: tokenizer, text rules, numbers,
// quotative and new-word checks, chat storage, the suggestion request, the theme palettes and
// the Lisu keyboard layout. That is the same thing LisuKit is on iOS, and for the same reason --
// it is the part worth testing, and a JVM test runs in seconds instead of on a device.
//
// `:app` is the Android app: Compose screens, camera and OCR, ONNX Runtime, storage paths.
// Anything that needs an Android API lives here, so the logic module stays portable and testable.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "LisuAndroid"
include(":lisukit", ":app")
