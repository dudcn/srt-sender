plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
// 업데이트 확인 서버 주소: 영크 서버와 같은 곳 (저장소에 올리지 않는 파일에서 읽음)
val apiUrl = rootProject.file("../영상크리에이티브/웹앱/web/api_url.txt").let { if (it.isFile) it.readText().trim().removePrefix("﻿") else "" }

android {
    namespace = "kr.chmbc.srtcast"
    compileSdk = 36
    defaultConfig {
        applicationId = "kr.chmbc.srtcast"
        minSdk = 26
        targetSdk = 35
        versionCode = 15
        versionName = "0.7.1"
        buildConfigField("String", "API_URL", "\"$apiUrl\"")
    }
    buildFeatures { buildConfig = true }
    // 가볍게: 휴대폰용(arm64) 따로, 에뮬레이터 시험용(x86_64) 따로
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    packaging { jniLibs { useLegacyPackaging = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17"; freeCompilerArgs += listOf("-Xskip-metadata-version-check") }
}
dependencies {
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")
    implementation("com.github.pedroSG94.RootEncoder:extra-sources:2.8.2")
    implementation("com.herohan:UVCAndroid:1.0.13")
    implementation("io.github.thibaultbee.srtdroid:srtdroid-core:1.9.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.gms:play-services-auth:21.3.0")
}
