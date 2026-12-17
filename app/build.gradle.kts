import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// The one version number, in gradle.properties. The version code follows from it, so a higher version is always a
// higher code (Android refuses an update with a lower code): 1.2.3 -> 1_002_003.
val voimaVersion: String = providers.gradleProperty("voimathor.version").get()
val voimaVersionCode: Int = voimaVersion.split('.').map { it.toInt() }.let { (major, minor, patch) ->
    require(minor < 1000 && patch < 1000) { "voimathor.version parts must be below 1000" }
    major * 1_000_000 + minor * 1_000 + patch
}

// The release key lives outside the repository (see docs/RELEASING.md). Every build is signed with it when it is
// present, so debug builds installed over ADB and releases installed by the updater can replace each other.
val releaseKey = Properties().apply {
    val path = providers.gradleProperty("voimathor.keystore").orNull
        ?: "${System.getProperty("user.home")}/.config/voimathor/keystore.properties"
    file(path).takeIf { it.isFile }?.inputStream()?.use { load(it) }
}

android {
    namespace = "fi.voima.thor"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "fi.voima.thor"
        // Thor-only: Android 13 (API 33).
        minSdk = 33
        targetSdk = 35
        versionCode = voimaVersionCode
        versionName = voimaVersion
        ndk { abiFilters += "arm64-v8a" }
        buildConfigField("String", "UPDATE_REPO", "\"azijnwater/Voimathor\"")
    }

    signingConfigs {
        if (!releaseKey.isEmpty) create("voimathor") {
            storeFile = file(releaseKey.getProperty("storeFile"))
            storePassword = releaseKey.getProperty("storePassword")
            keyAlias = releaseKey.getProperty("keyAlias")
            keyPassword = releaseKey.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("voimathor")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("voimathor")
        }
    }
    // Release lint over the three built-in modules takes minutes on the shared server; debug builds are what gets tested.
    lint { checkReleaseBuilds = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.maxHeapSize = "1536m" }
        }
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Voimathor launches its native panel daemon from nativeLibraryDir, so libs must be extracted.
        jniLibs.useLegacyPackaging = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.savedstate.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.foundation)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.datastore.preferences)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.datastore.preferences)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.test.manifest)
}
