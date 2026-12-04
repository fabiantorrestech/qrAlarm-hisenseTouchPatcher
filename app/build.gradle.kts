import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.hilt)
    alias(libs.plugins.room)
    alias(libs.plugins.ksp)
}

val keystorePropertiesFile: File = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystoreProperties.load(FileInputStream(keystorePropertiesFile))
}

android {
    namespace = "com.sweak.qralarm"
    compileSdk = 37
    compileSdkMinor = 1

    // Release signing comes from keystore.properties (local) or SIGNING_* environment variables
    // (GitHub Actions). Without either, release builds are left unsigned instead of failing.
    val signingStoreFile = keystoreProperties["storeFile"] as String?
        ?: System.getenv("SIGNING_STORE_FILE")
    val hasReleaseSigning = signingStoreFile != null && file(signingStoreFile).exists()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                keyAlias = keystoreProperties["keyAlias"] as String?
                    ?: System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = keystoreProperties["keyPassword"] as String?
                    ?: System.getenv("SIGNING_KEY_PASSWORD")
                storeFile = file(signingStoreFile!!)
                storePassword = keystoreProperties["storePassword"] as String?
                    ?: System.getenv("SIGNING_STORE_PASSWORD")
            }
        }
    }

    defaultConfig {
        minSdk = 26
        targetSdk = 37
        versionCode = 98
        versionName = "2.11.8"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // Two builds of the same fork, each with its own app id so both install next to upstream
    // QRAlarm and QRAlarm Pro:
    //  - eink:  Hisense Touch Lite (no camera, e-ink theme, code sheet / beacon / earbuds)
    //  - phone: a normal phone (camera + QR codes, normal themes)
    // Both get the fork's Pro-style features, the alarm guard and phone <-> Touch sync.
    flavorDimensions += "device"
    productFlavors {
        create("eink") {
            dimension = "device"
            applicationId = "com.sweak.qralarm.eink"
            versionNameSuffix = "-eink.2"
            buildConfigField("boolean", "USES_CAMERA", "false")
            buildConfigField("boolean", "IS_EINK_DEVICE", "true")
        }
        create("phone") {
            dimension = "device"
            applicationId = "com.sweak.qralarm.sync"
            versionNameSuffix = "-sync.1"
            buildConfigField("boolean", "USES_CAMERA", "true")
            buildConfigField("boolean", "IS_EINK_DEVICE", "false")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            // The "twin": installs next to the real app and is always in silent test mode
            // (eink/diag/SilentTestMode.kt), so alarms can be tested without any sound.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            // Adds the en-XA (accented) and ar-XB (RTL) pseudolocales to the device language list
            isPseudoLocalesEnabled = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    //noinspection WrongGradleMethod
    kotlin {
        compilerOptions {
            languageVersion = KotlinVersion.KOTLIN_2_3
        }
    }
    buildFeatures {
        compose = true
        viewBinding = true
        buildConfig = true
        aidl = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    dependenciesInfo {
        // Do not include binary representation of app dependencies:
        includeInApk = false
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    debugImplementation(libs.androidx.ui.tooling)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.ui.viewbinding)
    implementation(libs.androidx.media3.exoplayer)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.compose)
    implementation(libs.zxing.core)

    implementation(libs.androidx.core.splashscreen)
    implementation(libs.google.accompanist.permissions)
    implementation(libs.io.coil.compose)
    implementation(libs.io.coil.gif)
    implementation(libs.penfeizhou.frameanimation)
    implementation(libs.penfeizhou.awebp)
    implementation(libs.androidx.vectordrawable.animated)

    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.work.runtime)

    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    testImplementation(libs.junit)
    testImplementation(libs.test.parameter.injector)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.assertk)
    testImplementation(libs.mockk)
}
