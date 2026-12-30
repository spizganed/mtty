import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Each build shows when and from which commit it came. A "+": with changes that are not committed.
val buildDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
val buildCommit = providers.exec { commandLine("git", "describe", "--always", "--exclude=*", "--dirty=+") }
    .standardOutput.asText.get().trim().ifEmpty { "unknown" }
val mttydTarSha = providers.fileContents(layout.projectDirectory.file("src/main/assets/mttyd.tar")).asBytes.orNull?.let { bytes ->
    MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
}.orEmpty()

// The version: the file VERSION at the root (x.y.z), and the channel (docs/RELEASES.md). A stable build is "x.y.z"; a beta
// build (-PmttyBeta=N) is "x.y.z-beta.N". The code always rises:
// (x * 10000 + y * 100 + z) * 10000 + n, with n = 9999 for stable and n = N (1 to 9998) for a beta.
// AppUpdate.versionCode computes the same number from a release tag.
// -PmttyVersion=x.y.z: the next version, when VERSION names a release that exists already.
val baseVersion = ((findProperty("mttyVersion") as String?)?.trim()?.takeIf { it.isNotEmpty() } ?: rootProject.file("VERSION").readText().trim())
    .also { require(Regex("""\d+\.\d+\.\d+""").matches(it)) { "The version is not x.y.z: $it" } }
val betaNumber = (findProperty("mttyBeta") as String?)?.trim()?.takeIf { it.isNotEmpty() }
    ?.let { it.toIntOrNull()?.takeIf { n -> n in 1..9998 } ?: error("mttyBeta is a number from 1 to 9998: $it") }
val appVersion = if (betaNumber != null) "$baseVersion-beta.$betaNumber" else baseVersion
val appVersionCode = baseVersion.split('.').map { it.toInt() }.let { (x, y, z) -> (x * 10000 + y * 100 + z) * 10000 } + (betaNumber ?: 9999)

// The release signing key: see signingConfigs below.
val releaseProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".config/mtty-release/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    // No lint in a release build: it took about a minute on the phone. Run `gradlew lint` on its own.
    lint {
        checkReleaseBuilds = false
        // -PmttyNewApi (scripts/release.sh): only the calls that an Android of minSdk does not have, also in :term.
        if (providers.gradleProperty("mttyNewApi").isPresent) { checkOnly += "NewApi"; checkDependencies = true }
    }
    // Unit tests run on the JVM: an Android call such as Os.chmod (TarExtract) does nothing there instead of throwing.
    testOptions {
        unitTests.isReturnDefaultValues = true
        // MTTY_BIG=1 runs the tests of over a minute too (BigArchiveTest): each release does.
        unitTests.all { it.systemProperty("mtty.big", providers.environmentVariable("MTTY_BIG").getOrElse("")) }
    }
    namespace = "com.spizganed.mtty"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.spizganed.mtty"
        minSdk = 28
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        buildConfigField("String", "COMMIT", "\"$buildCommit\"")
        buildConfigField("String", "CHANNEL", if (betaNumber != null) "\"beta\"" else "\"stable\"")
        buildConfigField("String", "MTTYD_TAR_SHA", "\"$mttydTarSha\"")
    }

    // One debug key in the repo, so every build installs over the last.
    signingConfigs.getByName("debug") {
        storeFile = rootProject.file("keystore/debug.keystore")
    }

    // The release key lives outside git, in ~/.config/mtty-release/keystore.properties (storeFile, storePassword,
    // keyAlias, keyPassword). Without it a release build fails: an APK signed with another key cannot update the app.
    // Its own key; Play Protect warned about the debug key.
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
            // -PmttyProfile: a Dev build that is not debuggable, so ART runs it at about release speed. For frame and start-up
            // measurements (docs/BUILD.md). pt needs a debuggable build: install a normal debug build after the measurement.
            isDebuggable = !providers.gradleProperty("mttyProfile").isPresent
            resValue("string", "app_name", "mtty dev")
            buildConfigField("int", "MTTYD_PORT", "18767")
            buildConfigField("int", "DESKTOP_SLOT", "10")
            buildConfigField("int", "TS_SOCKS_PORT", "11055")
            buildConfigField("String", "TS_HOSTNAME", "\"mtty-dev\"")
        }
        release {
            // -PmttySmoke: the release build with an id of its own. It installs beside the real app, to see that R8 broke no start (docs/RELEASES.md).
            val smoke = providers.gradleProperty("mttySmoke").isPresent
            if (smoke) applicationIdSuffix = ".smoke"
            buildConfigField("int", "DESKTOP_SLOT", if (smoke) "20" else "0")
            resValue("string", "app_name", if (smoke) "mtty smoke" else "mtty")
            buildConfigField("int", "MTTYD_PORT", if (smoke) "28767" else "8767")
            buildConfigField("int", "TS_SOCKS_PORT", if (smoke) "21055" else "1055")
            buildConfigField("String", "TS_HOSTNAME", if (smoke) "\"mtty-smoke\"" else "\"mtty\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    // src/probe: a sound file in place of the microphone, for the Dev app and the smoke build. src/smoke: what scripts/smoke.sh asks.
    sourceSets.getByName("debug") { kotlin.srcDir("src/probe/kotlin") }
    if (providers.gradleProperty("mttySmoke").isPresent) sourceSets.getByName("release") {
        kotlin.srcDirs("src/probe/kotlin", "src/smoke/kotlin")
        manifest.srcFile("src/smoke/AndroidManifest.xml")
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    // sidepod and the X server run from the native lib folder: Android must unpack the libs to files.
    packaging { jniLibs { useLegacyPackaging = true; excludes += listOf("lib/x86/**", "lib/x86_64/**", "lib/armeabi-v7a/**") } }
    // The texts and tables of the other parts of BouncyCastle: R8 takes out classes, not files.
    packaging { resources { excludes += listOf("org/bouncycastle/**", "META-INF/versions/*/OSGI-INF/**") } }
    androidResources { noCompress += "bin" }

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
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(project(":kit"))
    implementation(project(":term"))
    implementation("androidx.annotation:annotation:1.11.0")
    implementation(files("libs/sherpa-onnx.aar")) // speech to text (Apache-2.0): tools/fetch-speech.sh
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("dev.snipme:highlights:1.2.0") // code colours for about 17 languages (Apache-2.0)
    implementation("com.mikepenz:multiplatform-markdown-renderer-m3:0.46.0") // GFM in the Markdown view of the file viewer (Apache-2.0)
    implementation("com.google.zxing:core:3.5.4") // reads the QR code of mtty Remote (Apache-2.0)
    implementation("org.bouncycastle:bcprov-jdk18on:1.87") // Ed25519 signatures of the SSH keys (MIT); R8 keeps only those classes
    testImplementation("junit:junit:4.13.2")
    // The real org.json: the Android stub in unit tests returns empty values.
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
