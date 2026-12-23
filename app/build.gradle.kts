plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

android {
    namespace = "com.digiclips.pro"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.digiclips.pro"
        minSdk = 26
        targetSdk = 35
        versionCode = 44
        versionName = "21.6.1"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        androidResources {
            localeFilters += listOf("en", "ta", "hi")
        }

        chaquopy {
            defaultConfig {
                version = "3.11"
                pip {
                    install("yt-dlp")
                }
            }
        }
    }

    val ksPath = System.getenv("DIGICLIPS_KEYSTORE_PATH") ?: ""
    val ksPass = System.getenv("DIGICLIPS_KEYSTORE_PASSWORD") ?: ""
    val ksAlias = System.getenv("DIGICLIPS_KEY_ALIAS") ?: ""
    val keyPass = System.getenv("DIGICLIPS_KEY_PASSWORD") ?: ""
    val hasReleaseSigning = ksPath.isNotBlank() && file(ksPath).exists() && ksPass.isNotBlank() && ksAlias.isNotBlank() && keyPass.isNotBlank()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = ksPass
                keyAlias = ksAlias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        getByName("release") {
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
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // Sherpa-ONNX 2.0.3 is built against ONNX Runtime 1.17.1.
            // Keep the Java/JNI bridge on the exact same ORT release; pickFirst alone is not version compatibility.
            pickFirsts += "**/libonnxruntime.so"
        }
        resources {
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.version"
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.media3.common.util.UnstableApi"
        )
    }
}

dependencies {
    val media3Version = "1.11.1"
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")

    implementation(files("libs/sherpa-onnx-2.0.3.aar"))
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.1")
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.17.1")
    implementation("org.opencv:opencv:4.10.0")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    // Android mockable android.jar does not implement org.json methods in local JVM tests.
    // Use the real JSON implementation on the unit-test runtime classpath.
    testImplementation("org.json:json:20240303")
}
