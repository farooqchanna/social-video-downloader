import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Reads optional signing credentials from ~/.gradle/gradle.properties
// (never checked into the repo). If absent, the release variant simply is
// unsigned and assembleRelease still builds.
val releaseProps = Properties().apply {
    val storeFilePath = providers.gradleProperty("VIDEO_DL_STORE_FILE").orNull
    if (storeFilePath != null) {
        setProperty("storeFile", storeFilePath)
        providers.gradleProperty("VIDEO_DL_STORE_PASSWORD").orNull?.let { setProperty("storePassword", it) }
        providers.gradleProperty("VIDEO_DL_KEY_ALIAS").orNull?.let { setProperty("keyAlias", it) }
        providers.gradleProperty("VIDEO_DL_KEY_PASSWORD").orNull?.let { setProperty("keyPassword", it) }
    }
}

android {
    namespace = "com.example.videodownloader"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.videodownloader"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // The youtubedl-android library ships prebuilt native binaries for these ABIs.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") }
    }

    signingConfigs {
        if (releaseProps.containsKey("storeFile")) {
            create("release") {
                storeFile = file(releaseProps.getProperty("storeFile"))
                storePassword = releaseProps.getProperty("storePassword")
                keyAlias = releaseProps.getProperty("keyAlias")
                keyPassword = releaseProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (releaseProps.containsKey("storeFile")) {
                signingConfig = signingConfigs.getByName("release")
            }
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

    // Required by youtubedl-android so the bundled .so files are extracted
    // at install time instead of being page-mapped from the APK. Mirrors
    // "packaging { jniLibs { useLegacyPackaging = true } }" from the blueprint.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    // Download engine: yt-dlp + ffmpeg, run on-device.
    implementation(libs.youtubedl.android.library)
    implementation(libs.youtubedl.android.ffmpeg)

    testImplementation(libs.junit)
}
