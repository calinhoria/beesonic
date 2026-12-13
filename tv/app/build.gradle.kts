plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.beesonic.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.beesonic.tv"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1-beta"
    }
    // Releases are signed with the project's key when one is given (see docs/releasing.md), else with this machine's
    // debug key, so a build from source installs without any setup.
    val keystore = System.getenv("BEESONIC_KEYSTORE")?.takeIf { it.isNotEmpty() }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("BEESONIC_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("BEESONIC_KEY_ALIAS") ?: "beesonic"
            keyPassword = System.getenv("BEESONIC_KEY_PASSWORD") ?: System.getenv("BEESONIC_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            // Not shrunk, as in tv-dlna: NewPipeExtractor reaches parts of itself by name.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    packaging { resources { excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/DEPENDENCIES") } }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5-patched")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
