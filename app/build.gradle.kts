plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.lembrete.agua"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lembrete.agua"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.1"
    }

    // Chave fixa guardada no segredo KEYSTORE_BASE64 do GitHub.
    // Com ela, cada nova versão instala por cima da anterior, sem desinstalar.
    val chave = System.getenv("KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.exists() && it.length() > 0 }
    signingConfigs {
        if (chave != null) {
            create("fixa") {
                storeFile = chave
                storeType = "PKCS12"
                storePassword = "lembrete-agua"
                keyAlias = "lembrete"
                keyPassword = "lembrete-agua"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (chave != null) signingConfigs.getByName("fixa")
                            else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
}
