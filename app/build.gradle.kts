plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
    id("com.google.devtools.ksp")
}
val isolatedQa = providers.gradleProperty("isolatedDeviceChecks").orNull == "true"
if (isolatedQa) layout.buildDirectory.set(file("build/isolated"))

android {
    namespace = "io.github.gernalix.sveglia"
    compileSdk = 36
    defaultConfig {
        applicationId = if (isolatedQa) "io.github.gernalix.sveglia.qa" else "io.github.gernalix.sveglia"
        manifestPlaceholders["appLabel"] = if (isolatedQa) "Alarms Everywhere QA" else "@string/app_name"
        minSdk = 28
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.0-rc.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            val jars = System.getenv("ROBOLECTRIC_JARS")
            if (!jars.isNullOrBlank()) it.systemProperty("robolectric.dependency.dir", jars)
            else it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        }
    }
    sourceSets["androidTest"].assets.srcDir("schemas")
    sourceSets["test"].resources.srcDir("schemas")
}
kotlin { jvmToolchain(17) }
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
// Debug e release scrivono lo stesso schema Room. Evitare letture di un JSON parziale.
tasks.matching { it.name == "kspReleaseKotlin" }.configureEach { mustRunAfter("kspDebugKotlin") }
dependencies {
    implementation(project(":core"))
    val bom = platform("androidx.compose:compose-bom:2025.10.01")
    implementation(bom)
    androidTestImplementation(bom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.room:room-runtime:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("com.google.android.gms:play-services-auth:21.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    testImplementation(kotlin("test-junit"))
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.room:room-testing:2.8.4")
    testImplementation("androidx.work:work-testing:2.10.5")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
