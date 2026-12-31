import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// 优先从环境变量读取正式签名参数（供 GitHub Actions 使用），其次兼容本地未提交的 keystore.properties
val localKeystoreProps = Properties().apply {
    val propFile = rootProject.file("keystore.properties")
    if (propFile.isFile) {
        FileInputStream(propFile).use { load(it) }
    }
}

fun signingProp(envKey: String, propKey: String): String {
    return System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: localKeystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
        ?: ""
}

val releaseKeystorePath = signingProp("RELEASE_KEYSTORE_PATH", "storeFile")
val releaseStorePassword = signingProp("RELEASE_STORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingProp("RELEASE_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingProp("RELEASE_KEY_PASSWORD", "keyPassword")
val hasReleaseSigning = releaseKeystorePath.isNotBlank() &&
    releaseStorePassword.isNotBlank() &&
    releaseKeyAlias.isNotBlank() &&
    releaseKeyPassword.isNotBlank()

android {
    namespace = "com.screenask"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.screenask"
        // 最低 Android 11，确保支持 AccessibilityService.takeScreenshot()
        minSdk = 30
        targetSdk = 35
        versionCode = 8
        versionName = "1.0.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseKeystorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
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
        buildConfig = true
    }

    androidResources {
        // 仅保留中英文系统组件资源，剔除 60+ 项未使用的多语种字符串资源
        localeFilters += listOf("zh", "en")
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/*.version",
                "META-INF/CHANGES",
                "META-INF/README.md",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json"
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.okhttp)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
