import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")
    namespace = "app.tiviate"
    compileSdk = 36

    // Google Play builds (-Pplay) are TVphile: the same code under Play's own name, icon (src/play/res) and package
    // (com.amitdevstudio.couchwave, kept from its first name, Couchwave TV), targeting Android 16 as new Play apps must.
    val play = project.hasProperty("play")
    defaultConfig {
        applicationId = if (play) "com.amitdevstudio.couchwave" else "app.tiviate"
        minSdk = 24
        targetSdk = if (play) 36 else 35
        versionCode = 80
        versionName = if (play) "1.4.0" else "0.9.29"
        resValue("string", "app_name", if (play) "TVphile" else "Tiviate")
        testInstrumentationRunner = "app.tiviate.TiviateTestRunner"
        // Each instrumented test runs in a fresh process with cleared app data.
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
        // F-Droid builds (-Pfdroid) leave updates to F-Droid: no GitHub check and no install permission.
        // Google Play builds leave them to Play, and also go without donation links and starting with the TV.
        buildConfigField("boolean", "SELF_UPDATE", (!project.hasProperty("fdroid") && !play).toString())
        buildConfigField("boolean", "PLAY", play.toString())
    }
    if (project.hasProperty("fdroid")) sourceSets["release"].manifest.srcFile("src/fdroid/AndroidManifest.xml")
    if (play) {
        sourceSets["release"].manifest.srcFile("src/play/AndroidManifest.xml")
        // Build types' resources win over main's: TVphile's icon and banner replace Tiviate's.
        listOf("debug", "release").forEach { sourceSets[it].res.srcDir("src/play/res") }
    }

    // No Google-encrypted dependency list in the APK: F-Droid and IzzyOnDroid reject it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        animationsDisabled = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        jniLibs {
            // The second player's libraries (libmpv) come compressed: stored as they are they added ~115 MB to the one APK.
            useLegacyPackaging = true
            pickFirsts += "**/libc++_shared.so"
        }
    }
}

// The GitHub APK leaves the second player out for x86 boxes (few, and ~25 MB more): it says so there. Debug builds keep it,
// for the emulators.
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        // libc++_shared too: only libmpv brings it (nothing else in the APK needs one).
        val mpvLibs = listOf("libmpv", "libplayer", "libavcodec", "libavdevice", "libavfilter", "libavformat", "libavutil", "libswresample", "libswscale", "libc++_shared")
        for (abi in listOf("x86", "x86_64")) for (lib in mpvLibs) variant.packaging.jniLibs.excludes.add("lib/$abi/$lib.so")
    }
}

kotlin { jvmToolchain(17) }

ksp {
    arg("room.generateKotlin", "true")
    // Exported schemas let migrations be checked, so an update never wipes the viewer's data.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    // Menu and option icons (Apache-2.0); R8 keeps only the ones used.
    implementation(libs.compose.icons)
    // Android TV home screen rows (Favorites, Recent).
    implementation(libs.tvprovider)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.tv.material)
    implementation(libs.coroutines.android)
    implementation(libs.profileinstaller)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.room.paging)
    // AC3/E-AC3/DTS/MP2 audio the TV chip cannot decode (GPL-3.0; see NOTICE).
    implementation(libs.media3.ffmpeg.decoder)
    implementation(libs.libmpv)
    ksp(libs.room.compiler)
    androidTestImplementation(libs.room.testing)
    // room-testing reads schemas with kotlinx-serialization-json 1.8.1; tests resolve against the app's
    // classpath, so the app carries the matching core (Room pulls in 1.7.3 otherwise).
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.paging.runtime)
    implementation(libs.paging.compose)
    implementation(libs.okhttp)
    implementation(libs.work.runtime)
    implementation(libs.datastore.preferences)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    // rtsp:// channels (IP cameras, some providers): report #132 crashed on one.
    implementation(libs.media3.exoplayer.rtsp)
    // DASH (.mpd): most DRM-protected channels (Widevine, ClearKey, PlayReady) come this way.
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.svg)
    // Recordings copied to a network folder (Settings → Recording) and played from it.
    implementation(libs.smbj)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.snakeyaml)
    testImplementation(libs.swagger.parser)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.work.testing)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.uiautomator)
    // Compose's test library brings Espresso 3.5, which fails on Android 16 phones; 3.7 works on both.
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.coroutines.test)
    androidTestUtil(libs.androidx.test.orchestrator)
    androidTestUtil(libs.androidx.test.services)
}

// OpenApiSpecTest reads docs/openapi.yaml, outside the module: Gradle must re-run the tests when it changes,
// or a spec-only edit would keep the last, now stale, results.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    inputs.file(rootProject.file("docs/openapi.yaml"))
}
