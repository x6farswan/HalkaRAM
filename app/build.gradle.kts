plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.halkaram.manager"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.halkaram.manager"
        minSdk = 30
        targetSdk = 30
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("HALKARAM_KEYSTORE_PATH")
            storeFile = keystorePath?.let { file(it) }
            storePassword = System.getenv("HALKARAM_STORE_PASSWORD")
            keyAlias = System.getenv("HALKARAM_KEY_ALIAS")
            keyPassword = System.getenv("HALKARAM_KEY_PASSWORD")
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
