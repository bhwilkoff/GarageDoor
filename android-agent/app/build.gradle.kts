plugins {
    id("com.android.application")
}

val versionFile = rootProject.file("../AppVersion.xcconfig").readLines()
fun versionSetting(name: String): String = versionFile
    .firstOrNull { it.trimStart().startsWith(name) }
    ?.substringAfter("=")?.trim()
    ?: error("$name not found in AppVersion.xcconfig")
val marketingVersion = versionSetting("MARKETING_VERSION")

// Release signing comes from the environment (CI secrets, or release.sh reading the
// macOS Keychain). Without it, release builds are left unsigned.
val signingStore: String? = System.getenv("SIGNING_STORE_FILE")

android {
    namespace = "org.humanshaped.garageagent"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.humanshaped.garageagent"
        minSdk = 33
        targetSdk = 36
        versionCode = versionSetting("CURRENT_PROJECT_VERSION").toInt()
        versionName = marketingVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            if (signingStore != null) {
                storeFile = file(signingStore)
                storeType = "pkcs12"
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: "garage-agent"
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD") ?: System.getenv("SIGNING_STORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (signingStore != null) signingConfig = signingConfigs.getByName("release")
        }
        // The copy the screen pictures are taken from (tools/shots.json): another app, with made-up data and no network.
        create("shots") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".shots"
        }
    }

    // The HomeKit test client is used on the phone and on the build machine.
    sourceSets {
        getByName("test").kotlin.directories.add("src/sharedTest/java")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/java")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is only a stub off the phone.
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("junit:junit:4.13.2")
}
