plugins {
    id("com.android.application")
    kotlin("android")
}
android {
    namespace = "org.example.alarmclient"
    compileSdk = 36
    defaultConfig {
        applicationId = "org.example.alarmclient"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
dependencies { implementation("androidx.activity:activity-ktx:1.11.0") }
