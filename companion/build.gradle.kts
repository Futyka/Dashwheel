// Dashwheel Companion: the small app on the driver's phone that shares its
// notifications (and later calls) with the launcher over the phone's hotspot.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.openauto.dash.companion"
    compileSdk = 36

    // Same release key as the launcher (see app/build.gradle.kts), supplied by CI.
    val keystorePath = providers.environmentVariable("KEYSTORE_FILE").orNull
    val releaseKeystore = keystorePath?.let { file(it) }?.takeIf { it.exists() }
    val onCi = providers.environmentVariable("CI").orNull == "true"
    gradle.taskGraph.whenReady {
        val buildsRelease = allTasks.any { it.project == project && it.name.contains("Release") }
        if (onCi && releaseKeystore == null && buildsRelease) {
            throw GradleException("CI release build without a keystore: see app/build.gradle.kts.")
        }
    }

    defaultConfig {
        applicationId = "com.openauto.dash.companion"
        minSdk = 29
        targetSdk = 36
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("VERSION_NAME") ?: "1.0"
    }

    // Same two editions as the launcher (app/build.gradle.kts). "github" updates
    // itself from the GitHub release; "play" is the Google Play edition: no
    // self-update and no install permission. Gate code on Edition.play.
    flavorDimensions += "edition"
    productFlavors {
        create("github") {
            dimension = "edition"
            buildConfigField("boolean", "PLAY", "false")
        }
        create("play") {
            dimension = "edition"
            // Its own package on Google Play, beside the launcher's com.dashwheel.app.
            applicationId = "com.dashwheel.companion"
            buildConfigField("boolean", "PLAY", "true")
        }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (releaseKeystore != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            // Qualcomm's NPU code is loaded by the NPU itself, from files: kept unpacked on the phone.
            useLegacyPackaging = true
            // Only the S25's NPU (Snapdragon 8 Elite, Hexagon V79): every other generation's is 20 MB more each.
            excludes += listOf(
                "**/libQnnDsp*.so", "**/libQnnGpu.so",
                "**/libQnnHtpV68*.so", "**/libQnnHtpV69*.so", "**/libQnnHtpV73*.so", "**/libQnnHtpV75*.so",
                "**/libQnnHtpV81*.so", "**/libQnnHtpV85*.so"
            )
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        localeFilters += listOf("en", "fr", "de", "es", "it", "pt", "nl", "pl", "ru", "hu", "lt", "tr")
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":link"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // Scans the pairing QR code the launcher shows.
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // Reads the car's registration certificate off its photo, on the phone (RegistrationCard).
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")
    // Road watch: the camera's picture and frames, and the small detector that finds the vehicles ahead.
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    // The road recorder: the camera's video in segments, with the time, place and speed drawn into it.
    implementation("androidx.camera:camera-video:1.4.1")
    implementation("androidx.camera:camera-effects:1.4.1")
    // 1.4.2, not 1.4.0: under 1.4.0 Qualcomm's NPU delegate reads the convolutions' zero points wrong and refuses them (S25).
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    // The detector on the phone's graphics chip where it can run there (RoadDetector).
    implementation("com.google.ai.edge.litert:litert-gpu:1.4.2")
    implementation("com.google.ai.edge.litert:litert-gpu-api:1.4.2")
    // The detector on a Snapdragon's NPU (Qualcomm's AI Engine, an S25's): faster and far cooler than the chip or the processor.
    implementation("com.qualcomm.qti:qnn-runtime:2.53.0")
    implementation("com.qualcomm.qti:qnn-litert-delegate:2.53.0")
    // Road watch's 3D map (RoadMap3D): the head unit's map library, Mapbox's tiles with the driver's token.
    // With its GeoJSON and Gson: the map's native library looks their classes up when it loads, and crashes without them.
    implementation("org.maplibre.gl:android-sdk:13.8.0")
    // JVM unit tests (companion/src/test): telling a call notification's buttons apart.
    testImplementation("junit:junit:4.13.2")
}
