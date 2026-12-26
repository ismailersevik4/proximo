plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version de l'appli : à augmenter à chaque nouvelle APK (versionCode +1).
val appVersionCode = 55
val appVersionName = "1.22.1"

android {
    namespace = "fr.proximo.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.proximo.app"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        vectorDrawables { useSupportLibrary = true }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Lecteur VLC : seulement les processeurs des téléphones (ARM 64 et 32 bits), pas ceux des émulateurs.
        ndk { abiFilters += setOf("arm64-v8a", "armeabi-v7a"); if (project.hasProperty("emulateur")) abiFilters += "x86_64" }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        // Bibliothèques du lecteur VLC compressées dans l'APK (sinon l'APK doublerait de poids).
        jniLibs.useLegacyPackaging = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") { isTransitive = false }
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-gif:2.7.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    // Moteur de VLC (LGPL 2.1) : lit tous les formats vidéo et audio, et les sous-titres.
    testImplementation("junit:junit:4.13.2")
    // Android simulé sur l'ordinateur : essais du réseau entre plusieurs téléphones (LanTest).
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.json:json:20240303")
    // Essais à plusieurs téléphones simulés, sur un vrai Android (émulateur) : sauvegarde du compte et fichiers joints.
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("junit:junit:4.13.2")
    implementation("org.videolan.android:libvlc-all:3.7.2") { exclude(group = "org.jetbrains.kotlin"); exclude(group = "androidx.legacy") }
}
