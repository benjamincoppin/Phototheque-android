import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Clé de signature personnelle : jamais dans le dépôt.
// Sur GitHub, elle vient des secrets KEYSTORE_BASE64 / KEYSTORE_PASSWORD ; en local, de app/keystore.properties.
val keyProps = Properties().apply {
    val f = file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
    val envPass = System.getenv("KEYSTORE_PASSWORD")
    if (!envPass.isNullOrEmpty() && file("phototheque.keystore").exists()) {
        setProperty("storeFile", "phototheque.keystore")
        setProperty("storePassword", envPass)
        setProperty("keyAlias", "phototheque")
        setProperty("keyPassword", envPass)
    }
}

android {
    namespace = "fr.phototheque.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.phototheque.app"
        minSdk = 30
        targetSdk = 35
        // Sur GitHub, chaque compilation reçoit un numéro qui augmente : il sert à détecter les mises à jour
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "1.2.$build"
    }

    signingConfigs {
        create("perso") {
            if (keyProps.getProperty("storeFile") != null) {
                storeFile = file(keyProps.getProperty("storeFile"))
                storePassword = keyProps.getProperty("storePassword")
                keyAlias = keyProps.getProperty("keyAlias")
                keyPassword = keyProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (keyProps.getProperty("storeFile") != null) signingConfigs.getByName("perso") else signingConfigs.getByName("debug")
        }
        debug {
            signingConfig = if (keyProps.getProperty("storeFile") != null) signingConfigs.getByName("perso") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
