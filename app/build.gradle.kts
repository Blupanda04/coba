import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use(::load)
    }
}

val spacePropertiesFile = rootProject.file("space.properties")
val spaceProperties = Properties().apply {
    if (spacePropertiesFile.exists()) {
        spacePropertiesFile.inputStream().use(::load)
    }
}

val rawSpaceUrl = spaceProperties.getProperty("space.url", "").trim()
val rawSpaceClientKey = spaceProperties.getProperty("space.clientKey", "").trim()
val spaceMask = MessageDigest.getInstance("SHA-256")
    .digest("$rawSpaceUrl|$rawSpaceClientKey|muse-space-vault-v1".toByteArray(Charsets.UTF_8))
fun encodeSecretHex(plain: String, mask: ByteArray): String {
    if (plain.isEmpty()) return ""
    val bytes = plain.toByteArray(Charsets.UTF_8)
    val sb = StringBuilder(bytes.size * 2)
    for (i in bytes.indices) {
        val salt = ((i * 31 + 17) and 0xFF)
        val enc = ((bytes[i].toInt() and 0xFF) xor (mask[i % mask.size].toInt() and 0xFF) xor salt) and 0xFF
        sb.append(String.format("%02x", enc))
    }
    return sb.toString()
}

val spaceMaskHex = spaceMask.joinToString("") { String.format("%02x", it.toInt() and 0xFF) }
val spaceEndpointHex = encodeSecretHex(rawSpaceUrl, spaceMask)
val spaceClientKeyHex = encodeSecretHex(rawSpaceClientKey, spaceMask)

android {
    namespace = "com.museai.container"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.peraja.musemulti"
        minSdk = 26
        targetSdk = 34
        val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
        versionCode = 15 + buildNumber
        versionName = "1.4.7.$buildNumber"

        buildConfigField("String", "SPACE_MASK_HEX", "\"$spaceMaskHex\"")
        buildConfigField("String", "SPACE_EP_HEX", "\"$spaceEndpointHex\"")
        buildConfigField("String", "SPACE_CK_HEX", "\"$spaceClientKeyHex\"")
    }

    signingConfigs {
        System.getenv("DEBUG_KEYSTORE")?.let { path ->
            getByName("debug") {
                storeFile = file(path)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".vpn"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("com.wireguard.android:tunnel:1.0.20230706")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
}
