plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.1.0"
}

android {
    namespace = "com.mysub"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mysub"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }
    signingConfigs {
        create("my") {
            storeFile = file("my.keystore")
            storePassword = "mysub2026"
            keyAlias = "mysub"
            keyPassword = "mysub2026"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("my") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
