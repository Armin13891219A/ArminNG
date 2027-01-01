import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing credentials are loaded strictly from outside the repository (never committed or zipped).
val externalSigningFile = File(
    System.getenv("SUBSCANNER_SIGNING_PROPS")
        ?: "${System.getProperty("user.home")}/.subscanner-signing/signing.properties"
)
val releaseProps = Properties().apply {
    if (externalSigningFile.isFile) {
        externalSigningFile.inputStream().use { load(it) }
    }
}
val hasReleaseSigning = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    .all { !releaseProps.getProperty(it).isNullOrBlank() } &&
    File(releaseProps.getProperty("storeFile")).isFile

android {
    namespace = "app.subscanner.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.subscanner.android"
        minSdk = 24
        targetSdk = 35
        versionCode = 68
        versionName = "1.5.4"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = File(releaseProps.getProperty("storeFile"))
                storePassword = releaseProps.getProperty("storePassword")
                keyAlias = releaseProps.getProperty("keyAlias")
                keyPassword = releaseProps.getProperty("keyPassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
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

    androidResources {
        // Our scanner uses pure inboundTag -> outboundTag routing ("AsIs") with no geoip/geosite rules.
        ignoreAssetsPattern = "geoip.dat:geosite.dat:geoip-only-cn-private.dat"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// A release build without real signing keys must fail loudly instead of silently
// producing an unsigned (or debug-signed) APK/AAB.
if (!hasReleaseSigning) {
    val releaseSigningError = "Release signing is not configured: provide " +
        "storeFile/storePassword/keyAlias/keyPassword via SUBSCANNER_SIGNING_PROPS or " +
        "~/.subscanner-signing/signing.properties. Refusing to build an unsigned release."
    // Packaging tasks only (assembleRelease, packageArm64-v8aRelease, bundleRelease;
    // bundleRelease pulls in signReleaseBundle, so it is covered): contains("Release")
    // also matched packageReleaseResources / bundleReleaseClassesToCompileJar and
    // blocked even compileReleaseKotlin / unit tests without signing keys.
    fun isReleasePackagingTask(taskName: String): Boolean =
        Regex("^(package|assemble|bundle|sign).*Release$").matches(taskName)
    gradle.taskGraph.whenReady {
        if (allTasks.any { it.project == project && isReleasePackagingTask(it.name) }) {
            throw org.gradle.api.GradleException(releaseSigningError)
        }
    }
    tasks.configureEach {
        if (isReleasePackagingTask(name)) {
            doFirst { throw org.gradle.api.GradleException(releaseSigningError) }
        }
    }
}

dependencies {
    implementation(files("libs/libv2ray.aar"))

    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Offline on-device translation (opt-in, default off; language
    // packs download only when the user enables it in Telegram
    // settings). ML Kit translate has no Play-services unbundled
    // variant, so this bundles libtranslate_jni.so (~6.8 MB); in
    // exchange translation works with no Play services dependency.
    implementation("com.google.mlkit:translate:17.0.3")

    // QR scanning (CameraX preview/analysis + ZXing decode)
    val cameraXVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraXVersion")
    implementation("androidx.camera:camera-camera2:$cameraXVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraXVersion")
    implementation("androidx.camera:camera-view:$cameraXVersion")
    implementation("com.google.zxing:core:3.5.3")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-tooling-preview")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
