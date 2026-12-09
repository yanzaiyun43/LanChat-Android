plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * 版本号：优先用 git describe，但只接受 3.x 的 tag。
 * 分支基于 v2.1 时 `git describe` 会返回 `v2.1-6-gxxxx`，绝不能让它冒充 v3 的版本号。
 * 没有 .git（源码包）或 tag 不属 3.x 时，统一回退。
 */
val fallbackVersionName = "3.0.0-dev"
val majorVersion = "3"
val rawGitVersion: String = runCatching {
    providers.exec {
        commandLine("git", "describe", "--tags", "--always")
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
}.getOrNull().orEmpty().removePrefix("v")

val gitVersionName: String = rawGitVersion.takeIf { it.startsWith("$majorVersion.") } ?: fallbackVersionName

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
        // debug 固定用自带调试证书：只有 release 才该沾正式密钥
        debug { }
        release {
            // 没有注入密钥时留 null：会产出 app-release-unsigned.apk，装不上，CI 也会拒绝
            signingConfig = if (hasFixedKey) signingConfigs.getByName("lanchat") else null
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
