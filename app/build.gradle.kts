plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.lspledger.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.lspledger.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-alpha"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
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

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons)

    // Miuix HyperOS/MIUI style Compose UI
    implementation(libs.miuix.android)

    // Real-time GPU frosted / liquid glass backdrop blur (Android 12+ RenderEffect, 120Hz smooth)
    implementation("dev.chrisbanes.haze:haze:1.5.2")

    // Modern Xposed API (libxposed API 102) + DexKit for obfuscation-proof WeChat hooks
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)
    implementation(libs.dexkit)

    // Lightweight pure-Java reader for legacy .xls (OLE2 BIFF8, e.g. Yimu Accounting exports)
    implementation("net.sourceforge.jexcelapi:jxl:2.6.12")

    // On-device ONNX Runtime (16 KB ELF aligned) for bge-base-zh-v1.5 Chinese semantic embeddings
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
}
