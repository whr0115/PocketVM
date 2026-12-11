plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.yourname.pocketvm"
    compileSdk = 35

    // Android 15 起 AOSP 支持 16KB 页；自带 .so 必须用 NDK r28+ / AGP 8.5.1+ 重编。
    // 这里锁死 NDK r28：16KB 页对齐的 .so 必须由 r28+ 编译。
    ndkVersion = "28.0.13004108"

    defaultConfig {
        applicationId = "com.yourname.pocketvm"
        minSdk = 26
        // ★ targetSdk 固定在 28：Android 10(API 29) 起，targetSdk>=29 的 App
        //   被 SELinux 禁止 exec() 自己私有数据目录里的文件（W^X）。
        //   proot 由 App 下载/导入到 files/bin/，必须能被 exec —— Termux / ZeroTermux
        //   也是把 targetSdk 锁在 28 来跑 proot 的。
        //   代价：上架 Play 不行（自用/侧载没问题），Android 14+ 会弹「旧版应用」提示。
        targetSdk = 28
        versionCode = 14
        versionName = "0.2.3"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // ★ 单一固定签名：debug / release 共用 keystore/pocketvm-release.jks。
    //   密钥不随本仓库分发，scripts/build-release.sh 会从私有 signature-key 仓库
    //   自动下载到该路径；任何机器产出的 APK 签名都一致，可直接覆盖安装。
    signingConfigs {
        create("pocketvm") {
            storeFile = rootProject.file("keystore/pocketvm-release.jks")
            storePassword = "pocketvm2026"
            keyAlias = "pocketvm"
            keyPassword = "pocketvm2026"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("pocketvm")
            isMinifyEnabled = false
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("pocketvm")
            isMinifyEnabled = false
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { buildConfig = true }
}

dependencies {
    // 第一版刻意不引第三方库：UI 用原生 View，tar 解包自己写。
}
