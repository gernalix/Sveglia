plugins {
    id("com.android.application")
    kotlin("android")
}
val isolatedQa = providers.gradleProperty("isolatedDeviceChecks").orNull == "true"
if (isolatedQa) layout.buildDirectory.set(file("build/isolated"))
android {
    namespace = "org.example.alarmclient"
    compileSdk = 36
    defaultConfig {
        applicationId = if (isolatedQa) "org.example.alarmclient.qa" else "org.example.alarmclient"
        manifestPlaceholders["alarmTarget"] = if (isolatedQa) "io.github.gernalix.sveglia.qa" else "io.github.gernalix.sveglia"
        manifestPlaceholders["appLabel"] = if (isolatedQa) "Client di prova QA" else "Client di prova"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
dependencies {
    implementation("androidx.activity:activity-ktx:1.11.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}
