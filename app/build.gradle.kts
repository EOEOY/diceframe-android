import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
    id("io.gitlab.arturbosch.detekt")
}

val localWheelsDir = rootProject.file("wheels")
val skipChaquopyPip = project.findProperty("DF_SKIP_CHAQUOPY_PIP")?.toString()?.equals("true", ignoreCase = true) == true

val keystorePath = System.getenv("ANDROID_KEYSTORE_PATH")
    ?: project.findProperty("DF_KEYSTORE_PATH")?.toString()
val keystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
    ?: project.findProperty("DF_KEYSTORE_PASSWORD")?.toString()
val keyAliasValue = System.getenv("ANDROID_KEY_ALIAS")
    ?: project.findProperty("DF_KEY_ALIAS")?.toString()
val keyPasswordValue = System.getenv("ANDROID_KEY_PASSWORD")
    ?: project.findProperty("DF_KEY_PASSWORD")?.toString()
val hasStableKeystore = !keystorePath.isNullOrBlank()
    && File(keystorePath).isFile
    && !keystorePassword.isNullOrBlank()
    && !keyAliasValue.isNullOrBlank()
    && !keyPasswordValue.isNullOrBlank()

val updateRepo = (project.findProperty("DF_UPDATE_REPO")?.toString())?.takeIf { it.isNotBlank() }
    ?: "diceframe/diceframe-android"
val coreVersionProp = (project.findProperty("DF_CORE_VERSION")?.toString())?.takeIf { it.isNotBlank() }
    ?: "0.0.0"

android {
    namespace = "com.diceframe.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.diceframe.app"
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("DF_VERSION_CODE")?.toString()?.toIntOrNull()) ?: 1
        versionName = (project.findProperty("DF_VERSION_NAME")?.toString()) ?: "0.1.0-exp"

        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        buildConfigField("String", "CORE_VERSION", "\"$coreVersionProp\"")
        buildConfigField("boolean", "ALLOW_UI_HOT_UPDATE", "true")

        ndk {
            // Python 3.13 on Chaquopy targets 64-bit ABIs (16KB page aligned).
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (hasStableKeystore) {
            create("stable") {
                storeFile = File(keystorePath!!)
                storeType = "PKCS12"
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasStableKeystore) {
                signingConfig = signingConfigs.getByName("stable")
            }
        }
        debug {
            if (hasStableKeystore) {
                signingConfig = signingConfigs.getByName("stable")
            } else {
                applicationIdSuffix = ".debug"
            }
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

    lint {
        checkReleaseBuilds = false
        abortOnError = true
        warningsAsErrors = false
        disable += setOf(
            "SetJavaScriptEnabled",
            "GradleDependency",
            "AndroidGradlePluginVersion",
            "NewerVersionAvailable",
            "MissingTranslation",
        )
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    parallel = true
}

chaquopy {
    defaultConfig {
        version = "3.13"

        project.findProperty("DF_BUILD_PYTHON")?.toString()?.takeIf { it.isNotBlank() }?.let {
            buildPython(it)
        }

        // Core Python packages (src/, scripts/, tools/) are unpacked side-by-side with
        // templates/prompts/static-v3 under filesDir/app_root/ so relative __file__ paths match desktop.
        if (!skipChaquopyPip) {
            pip {
                if (localWheelsDir.isDirectory) {
                    options("--find-links", localWheelsDir.absolutePath)
                }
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Zero-GMS offline QR scanning (CameraX + ZXing core)
    val cameraxVersion = "1.4.1"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
