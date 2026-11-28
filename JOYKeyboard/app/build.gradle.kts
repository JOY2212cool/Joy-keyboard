plugins {
    id("com.android.application")
}

android {
    namespace = "com.joykeyboard.ime"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.joykeyboard.ime"
        minSdk = 23
        targetSdk = 35
        versionCode = 4
        versionName = "1.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
