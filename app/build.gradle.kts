import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.ktlint)
}

android {
    namespace = "com.personaltrack"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.personaltrack"
        minSdk = 29
        targetSdk = 35
        versionCode = 83
        versionName = "0.25.11"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Keeps the APK's packaged resources to the languages the app actually ships (see
        // res/xml/locales_config.xml and data/settings/AppLocale.kt) instead of every locale a
        // dependency happens to carry strings for.
        resourceConfigurations += listOf("en", "fr", "es", "de")
        // Short commit SHA baked in by scripts/deploy.sh (-PgitSha=...); "unknown" for local/IDE
        // builds that don't pass it. Not surfaced in the UI — for crash triage / support only.
        buildConfigField("String", "GIT_SHA", "\"${(project.findProperty("gitSha") as String?) ?: "unknown"}\"")
        // Preprod-only field instrumentation (random settings mode, field log, field export; ADR 0007). A
        // compile-time constant: false here, so release and debug never run it and R8 strips it from release.
        buildConfigField("boolean", "FIELD_LAB", "false")
    }

    signingConfigs {
        create("release") {
            val ksFile = rootProject.file("keystore.properties")
            if (ksFile.exists()) {
                val props = Properties().apply { ksFile.inputStream().use { stream -> load(stream) } }
                storeFile = rootProject.file(props.getProperty("storeFile"))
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (rootProject.file("keystore.properties").exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        // Installable side-by-side with release on the same device (distinct applicationId):
        // built from develop, deployed to the preprod download page by scripts/deploy.sh.
        // Same minify/shrink/signing as release so preprod exercises exactly what prod will ship.
        create("preprod") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preprod"
            versionNameSuffix = "-preprod"
            buildConfigField("boolean", "FIELD_LAB", "true")
            matchingFallbacks += listOf("release")
            if (rootProject.file("keystore.properties").exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    sourceSets {
        getByName("test").assets.srcDir("$projectDir/schemas")
    }
    lint {
        error += setOf("MissingTranslation", "ExtraTranslation")
    }
}

// GNSS bench (scripts/eval/run_bench.sh) and owner-trip replay (scripts/eval/run_owner_trip.sh): forwards -Pbench.* and
// -Powner.* to the unit-test JVM as system properties. Without them BenchRunnerTest and OwnerTripReplayTest skip
// themselves, so testDebugUnitTest stays offline, fast and free of private data.
tasks.withType<Test>().configureEach {
    val benchProperties = project.properties.filterKeys { it.startsWith("bench.") || it.startsWith("owner.") }
    benchProperties.forEach { (key, value) -> systemProperty(key, value.toString()) }
    if (benchProperties.isNotEmpty()) {
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

ktlint {
    android.set(true)
    filter {
        exclude { it.file.path.contains("/build/") }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.play.services.location)
    implementation(libs.maplibre.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.kotlinx.coroutines.android)
    // Same version as the transitive MapLibre dependency, explicited for the DEM downloader.
    implementation(libs.okhttp)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.room.testing)
}
