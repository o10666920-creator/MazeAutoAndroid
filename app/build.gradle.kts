plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.mazeauto"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.mazeauto"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {\n    testImplementation("junit:junit:4.13.2")
    implementation("org.opencv:opencv:4.10.0")
}
