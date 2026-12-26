import java.util.Properties

plugins {
    id("com.android.application")
}

val cloudcap = Properties().apply {
    val file = rootProject.file("cloudcap.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun cloudcapString(key: String, default: String): String {
    val raw = cloudcap.getProperty(key) ?: default
    return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

val chunkSeconds = (cloudcap.getProperty("CLOUDCAP_CHUNK_SECONDS") ?: "4").toInt()
require(chunkSeconds in 3..5) { "CLOUDCAP_CHUNK_SECONDS muss zwischen 3 und 5 liegen" }

android {
    namespace = "info.schnecki.cloudcap"
    compileSdk = 37

    defaultConfig {
        applicationId = "info.schnecki.cloudcap"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        buildConfigField(
            "String",
            "SERVER_URL",
            cloudcapString("CLOUDCAP_URL", "https://schnecki.info/android/upload.php"),
        )
        buildConfigField("String", "AUTH_TOKEN", cloudcapString("CLOUDCAP_TOKEN", ""))
        buildConfigField("int", "CHUNK_SECONDS", chunkSeconds.toString())
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
}
