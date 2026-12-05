import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing secrets live OUTSIDE the source tree, in ../keystore/keystore.properties
// (storeFile, storePassword, keyAlias, keyPassword). Every update MUST be signed with this same key.
val keystoreDir = rootProject.file("../keystore")
val ksProps = Properties().apply {
    val f = File(keystoreDir, "keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.slamvision.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.slamvision.tv"
        minSdk = 21
        targetSdk = 35
        // Bump BOTH of these for every release you ship.
        versionCode = 16
        versionName = "1.7.2"

        // Where the channels/guide/now-playing feeds come from.
        buildConfigField("String", "API_BASE", "\"https://ring-channel-tv.emergent.host\"")
        // Optional update check. Leave empty ("") to turn it off.
        // Example: "https://ring-channel-tv.emergent.host/slamvision-version.json"
        buildConfigField("String", "UPDATE_CHECK_URL", "\"https://ring-channel-tv.emergent.host/slamvision-version.json\"")
    }

    signingConfigs {
        create("release") {
            if (ksProps.isNotEmpty()) {
                storeFile = File(keystoreDir, ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (ksProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    // Robolectric renders the On Demand screen to PNGs in unit tests (docs/ screenshots).
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Conscrypt has no Linux ARM build; the tests make no TLS calls through it.
        unitTests.all { it.systemProperty("robolectric.conscryptMode", "OFF") }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        // Sideloaded app, not published to Play: these Play-policy checks don't apply.
        disable += setOf("OldTargetApi", "GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion",
            // TV app with fixed English UI; the site icon is a full-bleed square by design.
            "SetTextI18n", "IconLauncherShape", "IconMissingDensityFolder")
        warningsAsErrors = false
    }
}

dependencies {
    val media3 = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-ui:$media3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
