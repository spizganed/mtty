plugins {
    id("com.android.library")
}

// The terminal core: a parser, a screen, keys and the view. No import of app code.
android {
    namespace = "com.spizganed.mtty.term"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The JVM tests of GhosttyTerminal load the host build of the shim: `tools/libghostty/build.sh host`.
    testOptions {
        unitTests.all { it.systemProperty("mtty.vt.host", file("build/native/libmtty-vt-host.so").absolutePath) }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":glide"))
    testImplementation("junit:junit:4.13.2")
}
