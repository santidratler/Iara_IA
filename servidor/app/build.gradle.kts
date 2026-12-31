import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// La versión sale de servidor/version.json (así la app y GitHub siempre coinciden)
val ver = JsonSlurper().parse(rootProject.file("version.json")) as Map<*, *>

android {
    namespace = "ar.iara.servidor"
    compileSdk = 35

    defaultConfig {
        applicationId = "ar.iara.servidor"
        minSdk = 26
        targetSdk = 35
        versionCode = (ver["versionCode"] as Number).toInt()
        versionName = ver["versionName"] as String
    }

    signingConfigs {
        create("iara") {
            val ks = System.getenv("IARA_KEYSTORE_FILE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("IARA_KEYSTORE_CLAVE")
                keyAlias = "iara"
                keyPassword = System.getenv("IARA_KEYSTORE_CLAVE")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (System.getenv("IARA_KEYSTORE_FILE") != null) signingConfigs.getByName("iara") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
