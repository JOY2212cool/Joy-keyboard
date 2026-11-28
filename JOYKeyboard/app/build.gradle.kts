import com.google.protobuf.gradle.id

plugins {
    id("com.android.application")
    id("com.google.protobuf") version "0.9.4"
}

android {
    namespace = "com.joykeyboard.ime"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.joykeyboard.ime"
        minSdk = 24
        targetSdk = 35
        versionCode = 12
        versionName = "1.5.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // Preserve the page-aligned native Mozc library layout on modern Android.
        jniLibs.useLegacyPackaging = true
    }
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:4.28.3"
    }
    generateProtoTasks {
        all().configureEach {
            builtins {
                id("java") { option("lite") }
            }
        }
    }
}

dependencies {
    implementation("androidx.emoji2:emoji2:1.6.0")
    implementation("com.google.protobuf:protobuf-javalite:4.28.3")
}
