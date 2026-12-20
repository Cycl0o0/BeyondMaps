import java.net.URI
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.screenshot)
}

// What belongs to this computer (git-ignored): sdk.dir, keys.dir when the keys are kept elsewhere, the key the final build
// is signed with, abi for a phone that is not 64-bit ARM, tripadvisor.spent, maps and relay (README.md, "Building").
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use(::load)
}

/** The folder of the key files, one service each: mapbox.api, here.api and so on (README.md, "Keys"). */
val keysDir: File = rootProject.file(localProperties.getProperty("keys.dir") ?: "keys")

/** The first line of a key file that is neither blank nor a comment; empty without one, and its service is off. */
fun key(name: String): String {
    val file = keysDir.resolve(name)
    if (!file.exists()) {
        logger.warn("BeyondMaps: no $name in $keysDir, its service will be off")
        return ""
    }
    val line = file.readLines().map { it.trim().removePrefix("\uFEFF") }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty()
    require(line.all { it.isLetterOrDigit() || it in "-_." }) { "$name holds characters no key has" }
    return if (line.startsWith("your_")) "" else line
}

/**
 * A site that asks the services in the app's place (`relay=https://maps.example.org`): the web version of this project.
 * It holds their keys and counts what is taken; the build is given none but Mapbox's token, which draws the map.
 */
val relay: String = localProperties.getProperty("relay").orEmpty().trim().trimEnd('/')

/** Such a site on this computer, without TLS: for a debug build alone. */
val relayIsLocal: Boolean = Regex("http://(localhost|127\\.0\\.0\\.1|10\\.0\\.2\\.2)(:\\d{1,5})?").matches(relay)
if (relay.isNotEmpty() && !relayIsLocal) {
    val address = runCatching { URI(relay) }.getOrNull()
    if (address?.scheme != "https" || address.host.isNullOrEmpty() || address.rawUserInfo != null || !address.rawPath.isNullOrEmpty() || address.rawQuery != null || address.rawFragment != null) {
        throw GradleException("local.properties: relay is the address of a site over TLS, with nothing after its name, as in relay=https://maps.example.org")
    }
}

/**
 * The base maps this build offers, in the order of `maps` in local.properties (`maps=Mapbox,Here`): all four without it.
 * The first is drawn when the one chosen cannot be. Through a site, Mapbox's alone: the map fetches its tiles by itself,
 * and those of the others would need their keys in the app.
 */
val baseMaps = listOf("Mapbox", "Here", "TomTom", "Esri")
val maps: List<String> = localProperties.getProperty("maps").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    .ifEmpty { if (relay.isEmpty()) baseMaps else listOf("Mapbox") }
maps.firstOrNull { it !in baseMaps }?.let { throw GradleException("local.properties: maps names \"$it\", which is none of ${baseMaps.joinToString()}") }
if (relay.isNotEmpty() && maps != listOf("Mapbox")) throw GradleException("local.properties: with relay, maps is Mapbox alone, or left out")

/**
 * An address the settings of the app link to (gradle.properties, or `-Psource.url=…`): none, or one over TLS that can be
 * written between quotes as it is.
 */
fun link(name: String): String {
    val address = providers.gradleProperty(name).orNull.orEmpty().trim()
    if (address.isNotEmpty() && (!address.startsWith("https://") || address.any { it.isWhitespace() || it in "\"'\\" })) {
        throw GradleException("gradle.properties: $name is either left empty or an address that starts with https://, with no space and no quote in it")
    }
    return address
}

/** Whoever has the app can read Mapbox's token in it: a public one (pk.), never a secret one. */
val mapboxToken: String = key("mapbox.api").also { require(!it.startsWith("sk.")) { "mapbox.api holds a secret token (sk.): an app is given a public one (pk.)" } }

/** A key of another service: none in a build that asks through a site, whatever the folder of the keys holds. */
fun held(name: String): String = if (relay.isEmpty()) key(name) else ""

android {
    namespace = "org.beyondmaps"
    // Android 17 to build with, for its notifications of measures; the app still targets 16.
    compileSdk { version = release(37) { minorApiLevel = 0 } }

    defaultConfig {
        applicationId = "org.beyondmaps"
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        // 64-bit ARM alone, unless local.properties names others (`abi=arm64-v8a,x86_64`): the Mapbox libraries for each
        // would add a third to the APK.
        ndk { abiFilters += (localProperties.getProperty("abi") ?: "arm64-v8a").split(',').map { it.trim() } }

        buildConfigField("String", "MAPBOX_TOKEN", "\"$mapboxToken\"")
        buildConfigField("String", "HERE_KEY", "\"${held("here.api")}\"")
        buildConfigField("String", "TOMTOM_KEY", "\"${held("tomtom.api")}\"")
        buildConfigField("String", "ESRI_KEY", "\"${held("arcgis.api")}\"")
        buildConfigField("String", "TRIPADVISOR_KEY", "\"${held("tripadvisor.api")}\"")
        buildConfigField("String", "YELP_KEY", "\"${held("yelp.api")}\"")
        buildConfigField("String", "GROK_KEY", "\"${held("grok.api")}\"")
        buildConfigField("String", "ACCUWEATHER_KEY", "\"${held("accuweather.api")}\"")
        buildConfigField("String", "MAPS", "\"${maps.joinToString(",")}\"")
        buildConfigField("String", "RELAY", "\"$relay\"")
        // What the Tripadvisor key has already given of its thousand answers for life, outside of this app.
        buildConfigField("int", "TRIPADVISOR_SPENT", "${localProperties.getProperty("tripadvisor.spent")?.trim()?.toIntOrNull()?.coerceIn(0, 1_000) ?: 0}")
        // Where the source of this build can be read (gradle.properties): the settings link to it.
        buildConfigField("String", "SOURCE_URL", "\"${link("source.url")}\"")
        // Where those who use this build can help pay for the keys it runs on: the settings link to it as well.
        buildConfigField("String", "FUNDING_URL", "\"${link("funding.url")}\"")
    }

    // The key of the final build, when local.properties names one: release.store, release.storePassword, release.alias and
    // release.keyPassword.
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

    androidResources {
        generateLocaleConfig = true
    }

    buildTypes {
        // For trying changes: its own app, next to the one used every day and without its data.
        debug {
            applicationIdSuffix = ".lab"
            versionNameSuffix = "-lab"
        }
        release {
            // `-Plab`: the final build under the lab's name, to try it before it replaces the one in use.
            if (project.hasProperty("lab")) applicationIdSuffix = ".lab"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without a key of one's own, this computer's debug key: enough for a phone it installs on over USB.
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

    // Every theme drawn as pictures on the computer (src/screenshotTest), on the parts the screens are made of.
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

// The tests read what the services would answer in testdata/, and what the phone and the site agree on in
// web/test/vectors.json: a change in either runs them again. What the app asks through a site is held against
// testdata/relay.json (RelayTest), which this writes again:
// ./gradlew :app:testDebugUnitTest --tests '*RelayTest*' -Drelay.write=true
tasks.withType<Test>().configureEach {
    inputs.files(rootProject.fileTree("testdata"), rootProject.file("web/test/vectors.json")).withPropertyName("fixtures").withPathSensitivity(PathSensitivity.RELATIVE)
    providers.systemProperty("relay.write").orNull?.let { systemProperty("relay.write", it) }
    // The same for what the app asks of a site when a browser is linked (testdata/pairing.json, PairingTest).
    providers.systemProperty("pairing.write").orNull?.let { systemProperty("pairing.write", it) }
}

// A site without TLS is for trying things on this computer: the final build asks none.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val local = relayIsLocal
    doFirst { if (local) throw GradleException("local.properties: relay is on this computer and without TLS, which a debug build alone may ask") }
}

// HERE's "Berlin" style, by day and by night, is HERE's own and is not in this repository. This asks HERE for it with the
// key of here.api and keeps it in the assets (git-ignored), where the HERE map reads it. Run once: ./gradlew :app:hereStyle
tasks.register("hereStyle") {
    group = "setup"
    description = "Fetches HERE's map style with the key of here.api, for the HERE base map."
    val key = key("here.api")
    val into = layout.projectDirectory.dir("src/main/assets/here").asFile
    doLast {
        require(key.isNotEmpty()) { "hereStyle needs a key of HERE in here.api" }
        for (light in listOf("day", "night")) {
            val style = URI("https://assets.vector.hereapi.com/styles/berlin/$light/mapbox/tilezen?apikey=$key").toURL().readText()
            require(style.trimStart().startsWith("{")) { "HERE did not answer with a style" }
            // The key is not kept in the file: the app puts its own where the tiles are asked for.
            into.resolve("berlin-$light.json").writeText(style.replace(key, "{key}"))
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.window)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    // The watch: what it and the phone say to each other, over the Data Layer of Wear OS.
    implementation(project(":link"))
    // The themes: the colors of the app, worked out from two of them.
    implementation(project(":palette"))
    implementation(libs.play.wearable)
    implementation(libs.kotlinx.coroutines.play)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.mapbox.maps)
    // The screen of the car (Android Auto).
    implementation(libs.androidx.car)
    implementation(libs.androidx.car.projected)
    implementation(libs.mapbox.car)
    // Linking a browser: the camera reads the code it shows.
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    screenshotTestImplementation(libs.screenshot.validation.api)
    screenshotTestImplementation(libs.androidx.compose.ui.tooling)
}
