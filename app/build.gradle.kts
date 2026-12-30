import java.net.URI
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// The one version number, in gradle.properties. The version code follows from it, so a higher version is always a
// higher code (Android refuses an update with a lower code): 1.2.3 -> 1_002_003.
val voimaVersion: String = providers.gradleProperty("voimathor.version").get()
val voimaDerivedCode: Int = voimaVersion.split('.').map { it.toInt() }.let { (major, minor, patch) ->
    require(minor < 1000 && patch < 1000) { "voimathor.version parts must be below 1000" }
    major * 1_000_000 + minor * 1_000 + patch
}

// voimathor.versionCode raises the code above the derived one. Publishing a nightly uses it to rebuild the newest full
// release with the nightly's code, so a nightly installs that release as an update (Android takes an equal code).
val voimaVersionCode: Int = providers.gradleProperty("voimathor.versionCode").orNull?.let { text ->
    val code = requireNotNull(text.toIntOrNull()?.takeIf { it > 0 }) { "voimathor.versionCode '$text' is not a positive number" }
    require(code >= voimaDerivedCode) { "voimathor.versionCode $code is below $voimaDerivedCode, the code of $voimaVersion" }
    code
} ?: voimaDerivedCode

// The format of the stored settings. Raise it with any change to a stored format that an older build can't read: the
// updater only goes back from a nightly to a stable build of the same format. The APK carries it as meta-data.
// Nightly 1.0.3 said 2 (frame targets became fixed rates, which an older build reads as shares of the screen rate).
// From 1.1.1 a switch to Stable saves them as shares first (PowerStore.saveAsScreenShares), so it is 1 again.
val settingsFormat = 1

// The Thor Lite test build: -Pvoimathor.lite=true makes a build that runs only on the Thor Lite. Every other build runs
// only on the Base, Pro and Max. The APK carries which one it is as meta-data, so a finished APK can be checked.
val lite: Boolean = providers.gradleProperty("voimathor.lite").getOrElse("false").toBooleanStrict()

// The Retroid Pocket Duo test: -Pvoimathor.duo=true makes a small app of its own from src/duo, with its own id, name and
// manifest and without permissions, native code, services or the updater. It borrows only the panel's drawing from the
// app. Every other build leaves src/duo out.
val duo: Boolean = providers.gradleProperty("voimathor.duo").getOrElse("false").toBooleanStrict()
// The Retroid Pocket Duo test build: Voimathor itself, for that device only. (voimathor.duo is the old logging app.)
val retroid = providers.gradleProperty("voimathor.retroid").orNull == "true"
require(listOf(duo, lite, retroid).count { it } <= 1) { "voimathor.duo, voimathor.lite and voimathor.retroid are different builds" }

// The GitHub API the updater asks. A local test server for the updater sets it to an http:// address; then that one
// host may be reached without TLS. Normal builds keep api.github.com and no cleartext.
val updateApi: String = providers.gradleProperty("voimathor.updateApi").getOrElse("https://api.github.com").trimEnd('/')
val updateMockHost: String? = updateApi.takeIf { it.startsWith("http://") }?.let { URI(it).host }

// The release key lives outside the repository. Every build is signed with it when it is
// present, so debug builds installed over ADB and releases installed by the updater can replace each other.
val releaseKey = Properties().apply {
    val path = providers.gradleProperty("voimathor.keystore").orNull
        ?: "${providers.systemProperty("user.home").get()}/.config/voimathor/keystore.properties"
    providers.fileContents(layout.projectDirectory.file(path)).asText.orNull?.let { load(it.reader()) }
}

android {
    namespace = "fi.voima.thor"
    compileSdk = 35
    ndkVersion = providers.gradleProperty("thor.ndkVersion").getOrElse("28.2.13676358")

    if (duo) {
        sourceSets["main"].apply {
            manifest.srcFile("src/duo/AndroidManifest.xml")
            java.srcDir("src/duo/java")
            res.srcDir("src/duo/res")
        }
        sourceSets["test"].java.srcDir("src/testDuo/java")
    } else externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = providers.gradleProperty("thor.cmakeVersion").getOrElse("3.22.1")
        }
    }

    defaultConfig {
        applicationId = if (duo) "fi.voima.duo" else "fi.voima.thor"
        // Thor-only: Android 13 (API 33).
        minSdk = 33
        targetSdk = 35
        versionCode = if (duo) 4 else voimaVersionCode
        versionName = if (duo) "0.4" else voimaVersion
        ndk { abiFilters += "arm64-v8a" }
        buildConfigField("String", "UPDATE_REPO", "\"azijnwater/Voimathor\"")
        buildConfigField("String", "UPDATE_API", "\"$updateApi\"")
        buildConfigField("int", "SETTINGS_FORMAT", "$settingsFormat")
        manifestPlaceholders["settingsFormat"] = settingsFormat
        buildConfigField("boolean", "THOR_LITE", "$lite")
        buildConfigField("boolean", "RETROID_DUO", "$retroid")
        manifestPlaceholders["builtFor"] = if (retroid) "DUO" else if (lite) "LITE" else "THOR"
    }

    // Keep in sync with res/xml/locales_config.xml and AppLanguage in Words.kt;
    // adding a language without listing it here strips its resources from the APK.
    androidResources {
        localeFilters += listOf("en", "zh-rCN")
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
            // Optional parallel installation for local ThorOS testing only.
            if (!duo && providers.gradleProperty("thor.testPackage").orNull == "true") {
                applicationIdSuffix = ".thorostest"
            }
            signingConfigs.findByName("voimathor")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), if (duo) "proguard-duo.pro" else "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("voimathor")
        }
        // Thor Lite release build as its own build type so a full release builds regular + Lite in one parallel run
        // without clobbering release intermediates. -Pvoimathor.lite=true on release still works for ad-hoc builds.
        create("releaseLite") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "THOR_LITE", "true")
            manifestPlaceholders["builtFor"] = "LITE"
        }
    }
    // Release lint takes minutes on a small build machine; debug builds are what gets tested.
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
            all {
                it.maxHeapSize = "1536m"
                // Short-lived Robolectric forks finish before C2 JIT pays back; C1 with a 256 MB code cache and
                // ParallelGC cuts JIT/GC thread contention so more parallel forks scale cleanly.
                it.jvmArgs("-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=256m", "-XX:+UseParallelGC")
                // scripts/build.sh sets this on the desktop, which has the memory for it.
                it.maxParallelForks = providers.gradleProperty("voimathor.testForks").map(String::toInt).getOrElse(1)
                val voimaShots = providers.environmentVariable("VOIMA_SHOTS").orNull
                val voimaIcons = providers.environmentVariable("VOIMA_ICONS").orNull
                val voimaConfig = providers.environmentVariable("VOIMA_CONFIG").orNull
                // The screenshot tests read these, so a run with them never counts as up to date.
                if (voimaShots != null || voimaIcons != null || voimaConfig != null) it.outputs.upToDateWhen { false }
                it.inputs.property("voimaTheme", providers.environmentVariable("VOIMA_THEME").orElse(""))
                // Render-only classes boot Robolectric Native Graphics sandboxes just to skip when their env var is unset.
                // Skip loading them during full runs unless requested explicitly via --tests or their env var.
                val hasExplicitTestFilter = gradle.startParameter.taskRequests.any { req ->
                    req.args.any { arg -> arg == "--tests" || arg.startsWith("--tests=") }
                }
                if (!hasExplicitTestFilter) {
                    if (voimaShots == null) {
                        it.exclude(
                            "fi/voima/thor/ScreenTour*Test.class",
                            "fi/voima/thor/PanelRenderTest.class",
                            "fi/voima/thor/AppPlacesShotTest.class",
                            "fi/voima/thor/SetupDualScreenShot*Test.class",
                            "fi/voima/thor/LightsDialogRenderTest.class",
                            "fi/voima/thor/KeyboardRenderTest.class",
                            "fi/voima/thor/ScreenshotTest.class",
                            "fi/voima/thor/power/overlay/OverlayShotsTest.class",
                            "fi/voima/thor/recents/RecentsRenderTest.class",
                        )
                    }
                    if (voimaIcons == null) it.exclude("fi/voima/thor/IconRenderTest.class")
                    if (voimaConfig == null) it.exclude("fi/voima/thor/ConfigPictureTest.class")
                }
            }
        }
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Voimathor launches its native panel daemon from nativeLibraryDir, so libs must be extracted.
        jniLibs.useLegacyPackaging = true
    }
}

// The update test build: a manifest overlay and network security config allowing cleartext to the mock host only.
abstract class UpdateMockNetworkConfig : DefaultTask() {
    @get:Input abstract val host: Property<String>
    @get:OutputDirectory abstract val res: DirectoryProperty
    @get:OutputFile abstract val manifest: RegularFileProperty

    @TaskAction fun write() {
        res.file("xml/update_mock_network.xml").get().asFile.apply { parentFile.mkdirs() }.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <network-security-config>
                <domain-config cleartextTrafficPermitted="true">
                    <domain includeSubdomains="false">${host.get()}</domain>
                </domain-config>
            </network-security-config>
            """.trimIndent() + "\n",
        )
        manifest.get().asFile.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:networkSecurityConfig="@xml/update_mock_network" />
            </manifest>
            """.trimIndent() + "\n",
        )
    }
}

if (updateMockHost != null) androidComponents.onVariants { variant ->
    val task = tasks.register<UpdateMockNetworkConfig>("${variant.name}UpdateMockNetworkConfig") {
        host.set(updateMockHost)
        res.set(layout.buildDirectory.dir("generated/updateMock/${variant.name}/res"))
        manifest.set(layout.buildDirectory.file("generated/updateMock/${variant.name}/AndroidManifest.xml"))
    }
    variant.sources.res?.addGeneratedSourceDirectory(task, UpdateMockNetworkConfig::res)
    variant.sources.manifests.addGeneratedManifestFile(task, UpdateMockNetworkConfig::manifest)
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    compileOnly(project(":hidden-stubs"))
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
