plugins { id("com.android.application") }
android {
    namespace = "t"
    compileSdk = 37
    defaultConfig { applicationId = "com.spizganed.prootrunner"; minSdk = 29; targetSdk = 37 }
    packaging { jniLibs { useLegacyPackaging = true } }
}
