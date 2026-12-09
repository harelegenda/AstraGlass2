import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "org.imdtv.iptvtv"
    compileSdk = 35
    packaging { resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF" }

    defaultConfig {
        applicationId = "com.astraglass2.iptv"
        // 25: Fire Stick 4K 1st gen (Fire OS 6 = Android 7.1) said "problem parsing the package" at 26 (#30).
        minSdk = 25
        targetSdk = 35
        versionCode = 26
        versionName = "0.9.10"
        val localProps = Properties().apply {
            val localFile = rootProject.file("local.properties")
            if (localFile.isFile) localFile.inputStream().use(::load)
        }
        fun configuredValue(name: String): String =
            providers.gradleProperty(name).orElse(localProps.getProperty(name, "")).get()
                .also { require(it.none { ch -> ch == '\r' || ch == '\n' }) { "Invalid $name" } }
        fun buildConfigString(value: String) = "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

        val driveClientId = configuredValue("GOOGLE_DRIVE_CLIENT_ID")
        val driveClientSecret = configuredValue("GOOGLE_DRIVE_CLIENT_SECRET")
        buildConfigField("String", "GOOGLE_DRIVE_CLIENT_ID", buildConfigString(driveClientId))
        buildConfigField("String", "GOOGLE_DRIVE_CLIENT_SECRET", buildConfigString(driveClientSecret))

        val tmdbToken = providers.gradleProperty("TMDB_API_TOKEN").orElse("").get()
        buildConfigField("String", "TMDB_API_TOKEN", "\"${tmdbToken.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        val goalApiKey = providers.gradleProperty("GOAL_API_KEY").orElse("").get()
        require(goalApiKey.none { it == '\r' || it == '\n' }) { "Invalid GOAL_API_KEY" }
        buildConfigField("String", "GOAL_API_KEY", "\"${goalApiKey.trim().replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        val supabaseUrl = providers.gradleProperty("SUPABASE_BASE_URL")
            .orElse("https://rgbkxreqwyqgfrhuvlps.supabase.co").get()
        require(supabaseUrl.matches(Regex("https://[A-Za-z0-9.-]+(:[0-9]+)?/?"))) { "SUPABASE_BASE_URL must be an HTTPS origin" }
        buildConfigField("String", "SUPABASE_BASE_URL", "\"${supabaseUrl.trimEnd('/')}\"")
        val basketballFeedUrl = providers.gradleProperty("BASKETBALL_FEED_URL")
            .orElse("${supabaseUrl.trimEnd('/')}/functions/v1/basketball-feed").get()
        require(basketballFeedUrl.none { it == '\r' || it == '\n' }) { "Invalid BASKETBALL_FEED_URL" }
        buildConfigField("String", "BASKETBALL_FEED_URL", buildConfigString(basketballFeedUrl.trim()))
    }

    // Release key, kept outside the repo: ~/.config/iptv-tv/keystore.properties (storeFile, storePassword, keyAlias,
    // keyPassword), or the file named by the IPTV_KEYSTORE_PROPERTIES environment variable. Without it, release builds
    // are signed with the debug key so anyone can build; those can't update an install signed with the release key.
    val keystoreProps = File(System.getenv("IPTV_KEYSTORE_PROPERTIES")
        ?: "${System.getProperty("user.home")}/.config/iptv-tv/keystore.properties")
    val releaseKey = if (keystoreProps.isFile) Properties().apply { keystoreProps.inputStream().use(::load) } else null
    signingConfigs {
        if (releaseKey != null) create("release") {
            storeFile = file(releaseKey.getProperty("storeFile"))
            storePassword = releaseKey.getProperty("storePassword")
            keyAlias = releaseKey.getProperty("keyAlias")
            keyPassword = releaseKey.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true // java.time on Android 7.1
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    sourceSets {
        // Robolectric only sees merged app assets, not test assets; debug-only so release ships without them.
        getByName("debug").assets.srcDir("$projectDir/schemas")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// The JVM suites use schema assets and Compose's test Activity, both intentionally debug-only.
// Reuse that resource/manifest fixture when testing release classes too; release APK packaging
// and its dependencies remain unchanged. Put this config before AGP's release test config.
afterEvaluate {
    tasks.named<Test>("testReleaseUnitTest") {
        dependsOn("generateDebugUnitTestConfig", "packageDebugUnitTestForUnitTest")
        classpath = files(layout.buildDirectory.dir(
            "intermediates/unit_test_config_directory/debugUnitTest/generateDebugUnitTestConfig/out"
        )) + classpath.filter {
            !it.invariantSeparatorsPath.contains("/unit_test_config_directory/releaseUnitTest/")
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.3")
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation("androidx.compose.material:material-icons-extended")
    implementation(libs.tv.material)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime)
    implementation(libs.coroutines.android)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.datastore.preferences)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash) // DASH (.mpd) streams: iptv-org's BBC channels and some providers
    implementation(libs.media3.ui)
    implementation(libs.media3.ffmpeg)
    implementation(libs.work.runtime)
    implementation(libs.coil.compose)
    implementation(libs.coil.svg) // OpenLigaDB includes SVG team badges
    implementation(libs.smbj) // recordings on a network share
    implementation(libs.zxing.core) // QR code for the log page

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.room.testing)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test) // touch gesture tests (Robolectric)
    debugImplementation(libs.compose.ui.test.manifest)
}
