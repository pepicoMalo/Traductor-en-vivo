plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "es.traductorenvivo.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "es.traductorenvivo.app"
        // Android 15: reconocedor en el dispositivo con audio propio y LE Audio maduros
        minSdk = 35
        targetSdk = 36
        versionCode = 4
        versionName = "0.2.0"

        // Solo móviles de 64 bits (todos los de Android 15+): la librería nativa de ML Kit para el resto de
        // arquitecturas triplica el tamaño de la APK
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        // Keystore de depuracion estandar de Android guardado en el repo (como en tdt-tv): cualquier maquina firma
        // igual y la APK se instala encima de la anterior sin desinstalar.
        getByName("debug") {
            storeFile = rootProject.file("signing/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.google.mlkit:translate:17.0.3")
    testImplementation("junit:junit:4.13.2")
}
