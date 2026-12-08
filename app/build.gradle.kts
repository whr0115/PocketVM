plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.yourname.pocketvm"
    compileSdk = 35

    // Android 15 起 AOSP 支持 16KB 页；自带 .so 必须用 NDK r28+ / AGP 8.5.1+ 重编。
    // 这里不锁死 NDK 版本号，请在 Android Studio 里装 r28 及以上并在 local.properties 指定。
    // ndkVersion = "28.0.13004108"

    defaultConfig {
        applicationId = "com.yourname.pocketvm"
        minSdk = 26
        // ★ targetSdk 固定在 28：Android 10(API 29) 起，targetSdk>=29 的 App
        //   被 SELinux 禁止 exec() 自己私有数据目录里的文件（W^X）。
        //   proot 由用户导入到 files/bin/，必须能被 exec —— Termux / ZeroTermux
        //   也是把 targetSdk 锁在 28 来跑 proot 的。
        //   代价：上架 Play 不行（自用/侧载没问题），Android 14+ 会弹「旧版应用」提示。
        targetSdk = 28
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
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
