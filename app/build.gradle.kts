plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// turnip uses only the Android framework (no AndroidX) plus OkHttp for the server connection.
// It can be compiled against any platform from API 23 up. CI uses 34; pass -Pturnip.compileSdk=23
// to build against an older local SDK.
val turnipCompileSdk = (findProperty("turnip.compileSdk") as String?)?.toInt() ?: 34

android {
    namespace = "app.turnip"
    compileSdk = turnipCompileSdk

    defaultConfig {
        applicationId = "app.turnip"
        minSdk = 23
        targetSdk = 34
        versionCode = 5
        versionName = "0.4.0"
        // The GitHub build sets TURNIP_SERVER to the Cloudflare address so the app connects on its own.
        // It's stored scrambled so it doesn't show up as plain text in the APK. That only stops a quick
        // look: anything inside an app can be dug out, so the server itself checks every request.
        val server = (System.getenv("TURNIP_SERVER") ?: "").filter { it.isLetterOrDigit() || it in ":/.-_" }
        val mix = "turnip/sprout"
        val blob = server.toByteArray().mapIndexed { i, b -> ((b.toInt() xor mix[i % mix.length].code xor (i * 37)) and 0xFF) }
            .joinToString("") { "%02x".format(it) }
        buildConfigField("String", "SERVER_BLOB", "\"$blob\"")
    }

    // A shared debug key (not a secret) so every build of turnip can install over the last one.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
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
    sourceSets["main"].java.srcDirs("src/main/kotlin")
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
