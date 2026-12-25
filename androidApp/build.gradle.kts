plugins {
    alias(libs.plugins.android.application)
    id("org.jetbrains.kotlin.android")
    alias(libs.plugins.compose.compiler)
    id("com.google.gms.google-services")
    id("com.google.firebase.crashlytics")
}

// Release signing values live outside the repo: ~/.gradle/gradle.properties or environment
// variables. Without them the release build still works but produces an unsigned APK.
fun signingValue(name: String): String? =
    providers.gradleProperty(name).orElse(providers.environmentVariable(name)).orNull
        ?.takeIf { it.isNotBlank() }

val releaseKeystore = signingValue("KODRIX_KEYSTORE")
val releaseStorePassword = signingValue("KODRIX_KEYSTORE_PASSWORD")

// -PkodrixBeside builds a debug app with its own id, which installs next to the real Kodrix and
// shares nothing with it. Its Firebase config has to name that id: see .github/workflows/phone-test.yml.
val beside = providers.gradleProperty("kodrixBeside").isPresent

android {
    namespace = "com.kodrix.zohaib.app"
    compileSdk = 34
    ndkVersion = "30.0.14904198"

    defaultConfig {
        applicationId = "com.kodrix.zohaib"
        minSdk = 28
        // Stay at 28: from 29 on, Android refuses to execute downloaded runtimes in app
        // storage (documents/LANGUAGE_PACKS.md §4, fallback 1). Not distributed on Play.
        targetSdk = 28
        versionCode = 7
        versionName = "2.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["appLabel"] = if (beside) "Kodrix Test" else "Kodrix"
    }

    signingConfigs {
        if (releaseKeystore != null && releaseStorePassword != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = releaseStorePassword
                keyAlias = signingValue("KODRIX_KEY_ALIAS") ?: "kodrix"
                keyPassword = signingValue("KODRIX_KEY_PASSWORD") ?: releaseStorePassword
            }
        }
    }

    lint {
        disable += "ExpiredTargetSdkVersion"
    }

    buildTypes {
        debug {
            if (beside) applicationIdSuffix = ".test"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/{DEPENDENCIES,LICENSE,LICENSE.txt,NOTICE,NOTICE.txt}"
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
}

dependencies {
    // Guava 31.1 arrives transitively via Firebase/Play services; 31.1 has two published
    // advisories (insecure temp directory, information disclosure), fixed in 32.0.0.
    constraints {
        implementation("com.google.guava:guava:32.0.0-android") {
            because("GHSA-7g45-4rm6-3mm3, GHSA-5mg8-w23w-74h3")
        }
    }

    implementation(project(":shared"))

    // Compose (for MainActivity)
    implementation(platform("androidx.compose:compose-bom:2024.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")

    // Firebase
    implementation(platform("com.google.firebase:firebase-bom:34.13.0"))
    implementation("com.google.firebase:firebase-crashlytics")
    implementation("com.google.firebase:firebase-analytics")
}
