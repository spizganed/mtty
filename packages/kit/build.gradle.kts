plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The look of mtty as parts for any app: tokens, theme, rows, dialogs, motion. No import of app code.
android {
    namespace = "com.spizganed.mtty.kit"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
    }

    buildFeatures { compose = true }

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
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(project(":term")) // GlideCursor: the message box and the terminal have the same cursor
}
