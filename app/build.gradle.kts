plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.linetracker"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.linetracker.v24"
        minSdk = 26
        targetSdk = 35
        versionCode = 31
        versionName = "24.0-multivideo-neural"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")

    // OpenCV Android SDK (Maven Central 공식 배포본)
    implementation("org.opencv:opencv:4.10.0")
}


