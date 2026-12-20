plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20"
    kotlin("kapt")
}

android {
    namespace = "com.qiyu.browser"
    compileSdk = 34

    // 签名密钥不再进仓库/写死在脚本：从 env 或 local.properties（CI 由 GitHub Secret 写入）读取。
    // 提供了 keystore 就用它（稳定签名、可覆盖安装）；否则回退 AGP 自动生成的 debug keystore。
    val rawKsFile = System.getenv("KS_FILE") ?: findProperty("ksFile") as? String
    if (rawKsFile != null && File(rawKsFile).exists()) {
        val ksFile = rawKsFile
        val ksPass = System.getenv("KS_PASS") ?: findProperty("ksPass") as? String ?: ""
        val ksAlias = System.getenv("KS_ALIAS") ?: findProperty("ksAlias") as? String ?: "qiyu"
        val ksKeyPass = System.getenv("KS_KEYPASS") ?: findProperty("ksKeyPass") as? String ?: ""
        signingConfigs {
            create("qiyu") {
                storeFile = File(ksFile)
                storePassword = ksPass
                keyAlias = ksAlias
                keyPassword = ksKeyPass
            }
        }
    }

    defaultConfig {
        applicationId = "com.qiyu.browser"
        minSdk = 26
        targetSdk = 28
        versionCode = 43
        versionName = "2.2.1"
        // 版本渠道：默认正式版(stable)；CI 传 -PappChannel=test 则标记为测试版。设置页“版本”行据此显示“正式版/测试版”。
        resValue("string", "app_channel", (findProperty("appChannel") as String?) ?: "stable")
    }

    buildTypes {
        debug {
            signingConfig = if (signingConfigs.findByName("qiyu") != null)
                signingConfigs.getByName("qiyu") else signingConfigs.getByName("debug")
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
    // proot/libproot-loader 以 .so 放 jniLibs，需解压到 nativeLibraryDir（App 内唯一可 execve 的位置，
    // filesDir 下 targetSdk29+ 被 W^X 拒 exec；proot be-root 的 uid 伪装也依赖 loader 在此正常 exec）。
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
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
