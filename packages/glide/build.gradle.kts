plugins {
    id("com.android.library")
}

// The gliding cursor, for the terminal and for the text fields of the kit. An app with the kit needs no terminal.
android {
    namespace = "com.spizganed.mtty.glide"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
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
