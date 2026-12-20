plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.smart.proxy"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.smart.proxy"
        minSdk = 21
        targetSdk = 34
        versionCode = 14
        versionName = "2.0.0"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    signingConfigs {
        create("smartproxy") {
            storeFile = file("smartproxy.keystore")
            storePassword = "smartproxy_store_pass"
            keyAlias = "smartproxy_key"
            keyPassword = "smartproxy_store_pass"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("smartproxy")
        }
        release {
            signingConfig = signingConfigs.getByName("smartproxy")
            isMinifyEnabled = true
            isShrinkResources = true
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("com.google.zxing:core:3.5.3")
}
