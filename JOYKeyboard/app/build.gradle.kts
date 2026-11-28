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
        versionCode = 13
        versionName = "1.4.5"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.emoji2:emoji2:1.6.0")
}
