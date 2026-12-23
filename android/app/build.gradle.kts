import java.util.Properties

plugins {
    id("com.android.application")
}

val ksProps = Properties()
val ksFile = rootProject.file("keystore.properties")
if (ksFile.exists()) {
    ksFile.inputStream().use { ksProps.load(it) }
}

android {
    namespace = "com.ultron.nexus"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ultron.nexus"
        minSdk = 26
        targetSdk = 36
        versionCode = 16
        versionName = "3.5.0"
    }

    signingConfigs {
        if (ksFile.exists()) {
            create("release") {
                storeFile = rootProject.file(ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (ksFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Zero external dependencies — pure Android SDK
}
