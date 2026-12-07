plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.peli.drawfloat"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.peli.drawfloat"
        minSdk = 24
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // 고정 서명 키: GitHub Secrets(DRAW_KEYSTORE_B64 등)로 CI가 keystore.jks 를 만들어 둠.
    // 키가 같아야 태블릿에서 지우지 않고 업데이트 설치가 됨.
    val ks = file("keystore.jks")
    signingConfigs {
        if (ks.exists()) {
            create("fixed") {
                storeFile = ks
                storePassword = System.getenv("DRAW_KEYSTORE_PASS") ?: ""
                keyAlias = System.getenv("DRAW_KEY_ALIAS") ?: "draw"
                keyPassword = System.getenv("DRAW_KEYSTORE_PASS") ?: ""
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (ks.exists()) signingConfig = signingConfigs.getByName("fixed")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = if (ks.exists()) signingConfigs.getByName("fixed") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
}
