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
val hasReleaseSigning = releaseProps.getProperty("storeFile")?.let { File(it).isFile } == true

android {
    namespace = "app.subscanner.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.subscanner.android"
        minSdk = 24
        targetSdk = 35
        versionCode = 48
        versionName = "1.3.3"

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
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}

// Fail loudly instead of silently producing an unsigned release APK.
gradle.taskGraph.whenReady {
    val releaseTasks = allTasks.any { task ->
        task.name.contains("Release") && !task.name.contains("UnitTest") && !task.name.contains("AndroidTest")
    }
    if (releaseTasks && !hasReleaseSigning) {
        throw GradleException(
            "Release signing is not configured: expected signing.properties at " +
                externalSigningFile.absolutePath + " (or SUBSCANNER_SIGNING_PROPS). " +
                "Refusing to build an unsigned release."
        )
    }
}