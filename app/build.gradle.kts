plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystore: String? = System.getenv("SIGNING_KEYSTORE")

android {
    namespace = "dev.wkim.dama"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.wkim.dama"
        minSdk = 29
        targetSdk = 35
        versionCode = 3
        versionName = "0.3.0"
        // 파이썬과 ffmpeg가 ABI마다 약 50MB라서 64비트 ARM만 담는다.
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("SIGNING_PASSWORD")
                keyAlias = "dama"
                keyPassword = System.getenv("SIGNING_PASSWORD")
            }
        }
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // 파이썬·ffmpeg 실행 파일은 설치할 때 풀려 있어야 실행된다.
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    val engine = "0.18.1"
    implementation("io.github.junkfood02.youtubedl-android:library:$engine")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$engine")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
