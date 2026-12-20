import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The app of the watch: the map on the wrist, the trip the phone guides, the departures in a tile.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.screenshot)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use(::load)
}
val keysDir: File = rootProject.file(localProperties.getProperty("keys.dir") ?: "keys")

/** As in the phone's build: the first line of a key file that is neither blank nor a comment. */
fun key(name: String): String {
    val file = keysDir.resolve(name).takeIf { it.exists() } ?: return ""
    val line = file.readLines().map { it.trim().removePrefix("\uFEFF") }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty()
    require(line.all { it.isLetterOrDigit() || it in "-_." }) { "$name holds characters no key has" }
    return if (line.startsWith("your_")) "" else line
}

android {
    namespace = "org.beyondmaps.wear"
    compileSdk { version = release(37) { minorApiLevel = 0 } }

    defaultConfig {
        // The phone's name: the Data Layer joins only apps of the same name and key.
        applicationId = "org.beyondmaps"
        // Wear OS 3.
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        // Watches still run 32-bit ARM as often as 64-bit.
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }

        // The watch draws Mapbox's map and no other: it is given no token in a build that does not offer that map (`maps` in
        // local.properties). A token read by whoever has the app is a public one (pk.), never a secret one.
        val mapbox = localProperties.getProperty("maps").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.let { it.isEmpty() || "Mapbox" in it }
        val token = if (mapbox) key("mapbox.api") else ""
        require(!token.startsWith("sk.")) { "mapbox.api holds a secret token (sk.): an app is given a public one (pk.)" }
        buildConfigField("String", "MAPBOX_TOKEN", "\"$token\"")
    }

    // As in the phone's build: the key named in local.properties, or this computer's debug key.
    signingConfigs {
        localProperties.getProperty("release.store")?.let { store ->
            create("release") {
                storeFile = rootProject.file(store)
                storePassword = localProperties.getProperty("release.storePassword")
                keyAlias = localProperties.getProperty("release.alias")
                keyPassword = localProperties.getProperty("release.keyPassword")
            }
        }
    }

    buildTypes {
        // As on the phone: the lab watch app talks to the lab phone app, and to it alone.
        debug {
            applicationIdSuffix = ".lab"
            versionNameSuffix = "-lab"
        }
        release {
            if (project.hasProperty("lab")) applicationIdSuffix = ".lab"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The phone's key: the Data Layer asks for the same.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    // The screens drawn as pictures on the computer (src/screenshotTest), without a watch to look at them on.
    experimentalProperties["android.experimental.enableScreenshotTest"] = true

    lint {
        disable += setOf("NewerVersionAvailable", "GradleDependency", "ChromeOsAbiSupport")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":link"))
    implementation(project(":palette"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.wear.compose.material3)
    implementation(libs.wear.compose.foundation)
    implementation(libs.androidx.wear)
    implementation(libs.androidx.wear.ongoing)
    implementation(libs.androidx.wear.phone)
    // Pages open on the phone: a watch has no browser.
    implementation(libs.androidx.wear.remote)
    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    implementation(libs.wear.protolayout.expression)
    implementation(libs.androidx.futures)
    implementation(libs.play.wearable)
    implementation(libs.play.location)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play)
    implementation(libs.mapbox.maps)

    testImplementation(libs.junit)
    screenshotTestImplementation(libs.screenshot.validation.api)
    screenshotTestImplementation(libs.androidx.compose.ui.tooling)
    // The tile drawn as the watch would, in the pictures: its resources must be in the app that draws them.
    debugImplementation(libs.wear.tiles.renderer)
}
