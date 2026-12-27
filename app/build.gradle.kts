import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

val localWheelsDir = rootProject.file("wheels")

android {
    namespace = "io.github.eoeoy.diceframe"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.eoeoy.diceframe"
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("DF_VERSION_CODE")?.toString()?.toIntOrNull()) ?: 1
        versionName = (project.findProperty("DF_VERSION_NAME")?.toString()) ?: "0.1.0-exp"

        ndk {
            // Python 3.13 on Chaquopy targets 64-bit ABIs (16KB page aligned).
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        // Keep diceframe_assets.zip uncompressed inside the APK so streaming extraction is fast.
        noCompress += listOf("zip")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"

        // Allow passing custom buildPython path via -PDF_BUILD_PYTHON=/path/to/python3.13
        project.findProperty("DF_BUILD_PYTHON")?.toString()?.takeIf { it.isNotBlank() }?.let {
            buildPython(it)
        }

        // DiceFrame loads .yml locale files and .json ruleset data via Path(__file__),
        // so `src` must be extracted to real filesystem files rather than zipimported.
        extractPackages("src")

        pip {
            if (localWheelsDir.isDirectory) {
                options("--find-links", localWheelsDir.absolutePath)
            }
            // Core runtime dependencies mirroring diceframe/requirements.txt
            // (local onnxruntime/numpy/tokenizers intentionally excluded on mobile).
            install("aiohttp>=3.9,<4")
            // Chaquopy's prebuilt Android wheel index provides cryptography 42.0.8.
            install("cryptography>=42,<46")
            install("edge-tts>=7.4.2,<8")
            install("Pillow>=10,<14")
            install("peewee>=4.5,<5")
            install("pypdf>=6.19,<7")
            install("pydantic-ai-slim==1.107.7")
            install("python-i18n[YAML]>=0.3.9,<0.4")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.google.android.material:material:1.12.0")
}
