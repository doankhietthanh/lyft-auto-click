plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.doankhietthanh.autoclick"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.doankhietthanh.autoclick"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":engine"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
