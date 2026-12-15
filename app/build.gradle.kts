plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "dev.rodip.meridian"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.rodip.meridian"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "3.0.0"
    }
    buildFeatures { compose = true }
    testOptions.unitTests.isIncludeAndroidResources = true
    val privateDir = file(System.getProperty("user.home") + "/.config/meridian/signing")
    if (privateDir.resolve("release.p12").exists()) {
        signingConfigs.create("localRelease") {
            storeFile = privateDir.resolve("release.p12")
            storePassword = privateDir.resolve("password").readText().trim()
            keyAlias = "meridian"
            keyPassword = storePassword
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("localRelease")
        }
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
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.compose.ui:ui:1.7.8")
    implementation("androidx.compose.foundation:foundation:1.7.8")
    implementation("androidx.compose.material:material-icons-core:1.6.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okio:okio:3.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20160810")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.compose.ui:ui-test-junit4:1.7.8")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.7.8")
}

tasks.withType<Test>().configureEach {
    // Opt-in TLS integration tests use a private SSH forward, never a bundled profile.
    if (listOf("MERIDIAN_PROFILE", "MERIDIAN_TAIL_PROFILE", "MERIDIAN_LINK_PROFILE", "MERIDIAN_SYNC_FIXTURE").any { System.getenv(it) != null }) {
        outputs.upToDateWhen { false }
    }
}
