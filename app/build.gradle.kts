plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ks = System.getenv("VAULT_KEYSTORE")

android {
    namespace = "com.gideon.vault"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.gideon.vault"
        minSdk = 30
        targetSdk = 34
        versionCode = (System.getenv("VAULT_VERSION_CODE") ?: "1").toInt()
        versionName = "1." + versionCode
    }

    signingConfigs {
        if (ks != null) {
            create("release") {
                storeFile = file(ks)
                storePassword = System.getenv("VAULT_KS_PASS")
                keyAlias = System.getenv("VAULT_KEY_ALIAS") ?: "vault"
                keyPassword = System.getenv("VAULT_KEY_PASS") ?: System.getenv("VAULT_KS_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (ks != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
