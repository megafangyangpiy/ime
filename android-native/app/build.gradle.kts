import java.util.Base64
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val megaVersionCode = System.getenv("MEGA_VERSION_CODE")?.toIntOrNull() ?: 30000001
val megaVersionName = System.getenv("MEGA_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "3.0.0"
val megaBuiltinSyncToken = (System.getenv("MEGA_BUILTIN_SYNC_TOKEN") ?: "").replace("\\", "").replace("\"", "")

android {
    namespace = "org.megarecharge.myime"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.megarecharge.myime"
        minSdk = 26
        targetSdk = 35
        versionCode = megaVersionCode
        versionName = megaVersionName
        buildConfigField("String", "DEFAULT_SYNC_TOKEN", "\"$megaBuiltinSyncToken\"")

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        val ksPropsFile = rootProject.file("keystore.properties")
        if (ksPropsFile.isFile) {
            val props = Properties().apply { ksPropsFile.inputStream().use { load(it) } }
            val keyB64 = props.getProperty("keyBase64", "").trim()
            val keyFile = if (keyB64.isNotEmpty()) {
                file("${layout.buildDirectory.get()}/release.jks").apply {
                    parentFile.mkdirs()
                    writeBytes(Base64.getDecoder().decode(keyB64))
                }
            } else {
                rootProject.file(props.getProperty("storeFile", "release.jks"))
            }
            create("release") {
                storeFile = keyFile
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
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
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
