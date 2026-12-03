plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20"
    kotlin("kapt")
}

android {
    namespace = "com.qiyu.browser"
    compileSdk = 34

    signingConfigs {
        create("qiyu") {
            storeFile = file("qiyu-debug.keystore")
            storePassword = "qiyu1234"
            keyAlias = "qiyu"
            keyPassword = "qiyu1234"
        }
    }

    defaultConfig {
        applicationId = "com.qiyu.browser"
        minSdk = 26
        targetSdk = 28
        versionCode = 39
        versionName = "2.0.0"
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("qiyu")
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    // Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    // Core
    implementation(libs.core.ktx)

    // Activity
    implementation(libs.activity.compose)

    // Lifecycle
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)

    // Room
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    kapt(libs.room.compiler)

    // Navigation
    implementation(libs.navigation.compose)

    // Coroutines
    implementation(libs.coroutines.android)

    // Coil
    implementation(libs.coil.compose)

    // 二维码扫码
    implementation(libs.zxing.embedded)
    implementation(libs.zxing.core)
    
    // SwipeRefreshLayout
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    // Termux 真终端（PTY + 终端渲染，容器功能用）
    implementation("com.github.termux.termux-app:terminal-view:0.118.3")
    implementation("com.github.termux.termux-app:terminal-emulator:0.118.3")
    implementation("com.google.guava:listenablefuture:1.0")
    // 内置 SSH 客户端：连容器内 sshd（root+pty）。
    implementation("com.github.mwiede:jsch:2.28.9")
}
