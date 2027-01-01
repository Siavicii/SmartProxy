plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.smart.proxy"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.smart.proxy"
        minSdk = 21
        targetSdk = 35
        versionCode = 40
        versionName = "2.5.11"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    signingConfigs {
        create("smartproxy") {
            // Signing material comes from the environment / CI secrets, never the repo.
            storeFile = file(System.getenv("SMARTPROXY_KEYSTORE") ?: "smartproxy.keystore")
            storePassword = System.getenv("SMARTPROXY_STORE_PASSWORD")
            keyAlias = System.getenv("SMARTPROXY_KEY_ALIAS") ?: "smartproxy_key"
            keyPassword = System.getenv("SMARTPROXY_KEY_PASSWORD")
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
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
