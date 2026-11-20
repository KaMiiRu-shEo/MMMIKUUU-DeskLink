// Android 应用模块：只包含最小空壳与自检页，不实现任何业务功能
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.mmmikuuu.desklink"
    compileSdk = 34
    // SDK 中只安装了 34.0.0，显式锁定可避免 AGP 去下载更高版本
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "com.mmmikuuu.desklink"
        minSdk = 26
        // 必须锁在 34：升到 35 会触发 dataSync 前台服务的 6 小时上限（F-22）
        targetSdk = 34
        // v0.6 收口（任务 20）：台账 42A / 88 条要求继续 bump，本轮升到 0.7.0/7
        versionCode = 13
        versionName = "0.13.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // MainActivity 不在这个任务里使用 BuildConfig，但 Debug 判重要靠它
        buildConfig = true
    }

    testOptions {
        unitTests {
            // android.util.Log 在 JVM 单测里没有实现，默认会抛 "not mocked"。
            // 置为 true 后这类系统方法返回默认值，SettingsStore 的 Log.e 才不会把测试炸掉
            isReturnDefaultValues = true
        }
    }
}

kotlin {
    compilerOptions {
        // Kotlin 字节码与 Java 17 保持一致
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Compose：Activity 承载、UI、基础布局、Material 3
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    // 任务书指定的依赖：网络、序列化、持久化
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)
    // 任务 33：二维码解码。只引 zxing:core（纯 JVM），相机预览用系统 Camera2 + TextureView，
    // 不引 CameraX / ML Kit —— 用户只授权新增这一个依赖。
    implementation(libs.zxing.core)

    // JVM 单元测试
    testImplementation(libs.junit)
    // 协程测试：runTest / 虚拟时间，用来测 SettingsStore 的读写与防抖
    testImplementation(libs.kotlinx.coroutines.test)
}
