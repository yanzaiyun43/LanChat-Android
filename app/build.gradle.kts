plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * 版本号：优先用 git describe；没有 .git（例如源码包）时回退固定值，
 * 不再像 v2 那样因为 `git` 不可用而直接构建失败。
 */
val fallbackVersionName = "3.0.0-dev"
val gitVersionName: String = runCatching {
    providers.exec {
        commandLine("git", "describe", "--tags", "--always")
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
}.getOrNull().orEmpty().removePrefix("v").ifEmpty { fallbackVersionName }

val gitCommitCount: Int = runCatching {
    providers.exec {
        commandLine("git", "rev-list", "--count", "HEAD")
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().toInt()
}.getOrNull() ?: 0

android {
    namespace = "com.lans.chat"
    // AGP 9 起 Kotlin 内置，不再需要 org.jetbrains.kotlin.android 插件
    // compileSdkMinor：Android 16 起有次版本 SDK，2026 年的 androidx 要求 37.1
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.lans.chat"
        minSdk = 24
        targetSdk = 37
        versionCode = 300 + gitCommitCount
        versionName = gitVersionName
    }

    // CI 注入 LANCHAT_KEYSTORE_FILE 时使用固定签名；本地无该变量时回退默认 debug keystore
    val keyFile = providers.environmentVariable("LANCHAT_KEYSTORE_FILE").orNull
    val hasFixedKey = keyFile != null && rootProject.file(keyFile).exists()

    signingConfigs {
        if (hasFixedKey) {
            create("lanchat") {
                storeFile = rootProject.file(keyFile!!)
                storePassword = providers.environmentVariable("LANCHAT_STORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("LANCHAT_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("LANCHAT_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        debug {
            if (hasFixedKey) signingConfig = signingConfigs.getByName("lanchat")
        }
        release {
            if (hasFixedKey) signingConfig = signingConfigs.getByName("lanchat")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
}
