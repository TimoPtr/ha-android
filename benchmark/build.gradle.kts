plugins {
    alias(libs.plugins.android.test)
}

// Compares the WebSurface and AndroidView paths of the frontend screen, see FrontendBenchmark.
android {
    namespace = "io.homeassistant.companion.android.benchmark"
    compileSdk = libs.versions.androidSdk.compile.get().substringBefore(".").toInt()
    compileSdkMinor = libs.versions.androidSdk.compile.get().substringAfter(".", "0").toInt()

    defaultConfig {
        minSdk = 31
        targetSdk = libs.versions.androidSdk.target.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        missingDimensionStrategy("version", "minimal")
    }

    buildTypes {
        create("release") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true
}

androidComponents {
    beforeVariants { it.enable = it.buildType == "release" }
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.ext)
    implementation(libs.androidx.test.uiautomator)
}
