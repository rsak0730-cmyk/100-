plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.google.services) apply false
}

// Firebase is wired only when the project owner has placed their own
// google-services.json in this module (see FIREBASE_SETUP.md). Without it
// the build still compiles and runs: authentication uses the local mock
// provider behind the liquid sign-in preview, and the existing PIN unlock
// flow remains the gate. Never commit service-account credentials.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

android {
    namespace = "com.aegisvault.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aegisvault.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        // ONE fixed debug keystore, committed at aegisvault/android/debug.keystore,
        // so every machine and every CI run signs debug builds with the SAME
        // certificate. The default per-machine ~/.android/debug.keystore made
        // each CI APK carry a fresh ephemeral key: Firebase rejected its
        // fingerprint (Google Sign-In broken on CI builds) and Android refused
        // CI-to-CI updates as signature mismatches.
        //
        // DEBUG ONLY. The passwords below are the standard public Android
        // debug passwords ("android") — this key must NEVER sign a release
        // build or anything distributed outside the owner devices, and if
        // this repo is ever made public the key must be rotated and its
        // Firebase fingerprints re-registered. Release keystores/passwords
        // must never be committed (see FIREBASE_SETUP.md).
        create("projectDebug") {
            storeFile = rootProject.file("debug.keystore")
            storeType = "PKCS12"
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // No applicationIdSuffix: debug installs as com.aegisvault.app,
            // the same ID as release (and the one StealthManager hard-codes).
            // Only ONE Android app/Fingerprint set to register in Firebase.
            // Trade-off: debug and release can no longer sit side by side.
            versionNameSuffix = "-debug"
            signingConfig = signingConfigs.getByName("projectDebug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Intentionally UNSIGNED until a real release keystore exists.
            // `assembleRelease` produces app-release-unsigned.apk, which will
            // not install — that is deliberate, not a bug. Never assign
            // projectDebug here; configure a release signingConfig backed by
            // a private keystore (env/key.properties, both git-ignored)
            // before building anything distributable.
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-Xjvm-default=all",
            // Media3's DataSource / PlayerView surface is annotated @UnstableApi.
            // Pinning the version in libs.versions.toml keeps that contract stable;
            // opting in here avoids 40+ redundant @OptIn sites.
            "-opt-in=androidx.media3.common.util.UnstableApi",
        )
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
            )
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

// Room's schema output location (kept in VCS so migrations are reviewable).
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work.runtime)
    // Firebase Auth + Android Credential Manager (Google sign-in). The SDKs
    // are compile-time only until FirebaseApp is actually configured; all
    // call sites fail gracefully to the mock provider (see auth package).
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.session)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.biometric)
    implementation(libs.androidx.security.crypto)
    implementation(libs.bouncycastle)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.exifinterface)

    // Intruder selfie. Core + camera2 + lifecycle only: no camera-view or
    // extensions, which would add ~3 MB of UI code the silent capture never uses.
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.gson)
    implementation(libs.coil.compose)

    testImplementation(libs.junit)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
