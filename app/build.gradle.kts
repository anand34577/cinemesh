import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.cinemesh.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.cinemesh.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.0"
    }

    // Release signing comes from keystore.properties (git-ignored), never from the repository:
    //   see keystore.properties.example for the four keys it needs.
    // Without it a release build is produced unsigned, ready for Play App Signing upload tooling.
    val keystoreFile = rootProject.file("keystore.properties")
    val releaseSigning = if (keystoreFile.exists()) {
        val props = Properties().apply { keystoreFile.inputStream().use(::load) }
        signingConfigs.create("release") {
            storeFile = rootProject.file(props.getProperty("storeFile"))
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
        }
    } else {
        null
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            releaseSigning?.let { signingConfig = it }
        }
        debug {
            versionNameSuffix = "-debug"
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.kotlin_module", "DebugProbesKt.bin")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:domain"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:room"))
    implementation(project(":core:mediaserver"))
    implementation(project(":core:crypto"))
    implementation(project(":core:library"))
    implementation(project(":core:proto"))
    implementation(project(":core:transport"))
    implementation(project(":core:pairing"))
    implementation(project(":core:discovery"))
    implementation(project(":core:player"))
    implementation(project(":core:relay"))

    implementation(project(":feature:home"))
    implementation(project(":feature:library"))
    implementation(project(":feature:devices"))
    implementation(project(":feature:together"))
    implementation(project(":feature:settings"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.gms.code.scanner)
    implementation(libs.zxing.core)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    // The library screen plays this phone's own files straight from their document uri, so the app
    // needs the player view itself, not only the streaming client inside :core:player.
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    // AC3, E-AC3, DTS, TrueHD and friends: film audio many phones cannot decode in hardware.
    implementation(libs.media3.ffmpeg.decoder)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
}
