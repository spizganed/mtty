import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The About page shows when and from which commit the build came.
val buildDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
val buildCommit = providers.exec { commandLine("git", "rev-parse", "--short", "HEAD") }
    .standardOutput.asText.get().trim().ifEmpty { "unknown" }

// The version: the file VERSION at the root (x.y.z). The code grows with it: x * 10000 + y * 100 + z. The updater compares
// the name with the tag of a GitHub release (v<x.y.z>). scripts/release.sh makes the release.
val appVersion = rootProject.file("VERSION").readText().trim()
val appVersionCode = appVersion.split('.').map { it.toInt() }.let { (x, y, z) -> x * 10000 + y * 100 + z }

// The release signing key: see signingConfigs below.
val releaseProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".config/mtty-release/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    // No lint in a release build: it took about a minute on the phone. Run `gradlew lint` on its own.
    lint { checkReleaseBuilds = false }
    // Unit tests run on the JVM: an Android call such as Os.chmod (TarExtract) does nothing there instead of throwing.
    testOptions { unitTests.isReturnDefaultValues = true }
    namespace = "com.spizganed.mtty"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.spizganed.mtty"
        minSdk = 28
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        buildConfigField("String", "COMMIT", "\"$buildCommit\"")
    }

    // One debug key in the repo, so every build installs over the last.
    signingConfigs.getByName("debug") {
        storeFile = rootProject.file("keystore/debug.keystore")
    }

    // The release key lives outside git, in ~/.config/mtty-release/keystore.properties (storeFile, storePassword,
    // keyAlias, keyPassword). Without it a release build fails: an APK signed with another key cannot update the app.
    // Was: release signed with the debug key from the repo. Is: its own key; Play Protect warned about the debug key.
    signingConfigs.create("release") {
        if (releaseProps.isNotEmpty()) {
            storeFile = File(releaseProps.getProperty("storeFile"))
            storePassword = releaseProps.getProperty("storePassword")
            keyAlias = releaseProps.getProperty("keyAlias")
            keyPassword = releaseProps.getProperty("keyPassword")
        }
    }

    // Release: R8 and no debuggable flag. Compose in a debug build is too slow to judge the frame rate.
    // Two installs side by side: release is the one for real work, debug (".dev") is for tests and changes.
    // Each has its own data, its own icon label and its own mttyd port, so both can run at once.
    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            resValue("string", "app_name", "mtty dev")
            buildConfigField("int", "MTTYD_PORT", "18767")
            buildConfigField("int", "SYNC_PORT", "28384")
            // mtty sync: its own local API port in the Dev app; the link port too, so the two apps do not clash.
            buildConfigField("int", "MTTY_SYNC_API_PORT", "18390")
            buildConfigField("int", "MTTY_SYNC_PEER_PORT", "18391")
            buildConfigField("int", "DESKTOP_SLOT", "10")
            buildConfigField("int", "TS_SOCKS_PORT", "11055")
            buildConfigField("String", "TS_HOSTNAME", "\"mtty-dev\"")
        }
        release {
            buildConfigField("int", "DESKTOP_SLOT", "0")
            resValue("string", "app_name", "mtty")
            buildConfigField("int", "MTTYD_PORT", "8767")
            buildConfigField("int", "SYNC_PORT", "18384")
            buildConfigField("int", "MTTY_SYNC_API_PORT", "8390")
            buildConfigField("int", "MTTY_SYNC_PEER_PORT", "8391")
            buildConfigField("int", "TS_SOCKS_PORT", "1055")
            buildConfigField("String", "TS_HOSTNAME", "\"mtty\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    // fastroot and the X server run from the native lib folder: Android must unpack the libs to files.
    packaging { jniLibs { useLegacyPackaging = true } }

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

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set("mtty-${variant.name}.apk")
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("dev.chrisbanes.haze:haze:1.7.1") // backdrop blur for the Glass style
    implementation(project(":term"))
    implementation("androidx.annotation:annotation:1.11.0")
    implementation("org.tukaani:xz:1.10") // the Arch rootfs of the LXC image server is .tar.xz (public domain)
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    testImplementation("junit:junit:4.13.2")
    // The real org.json: the Android stub in unit tests returns empty values.
    testImplementation("org.json:json:20240303")
}
