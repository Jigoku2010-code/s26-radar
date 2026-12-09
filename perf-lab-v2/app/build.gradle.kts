import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing credentials are read from keystore.properties (never committed).
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "dev.perflab"
    compileSdk = 34

    defaultConfig {
        // Galaxy A52s 5G launched on Android 11 (API 30), Galaxy A23 5G on Android 12 (API 31).
        minSdk = 30
        targetSdk = 34
        versionCode = 5
        versionName = "3.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // One code base, one APK per phone. The application ids and signing keys are the v1 ones,
    // so v2 installs as an update over v1 and keeps its history.
    flavorDimensions += "phone"
    productFlavors {
        create("a52s") {
            dimension = "phone"
            applicationId = "dev.a52s.perflab"
            resValue("string", "app_name", "A52s Perf Lab")
            buildConfigField("String", "TARGET_PHONE", "\"Galaxy A52s 5G\"")
            buildConfigField("String", "TARGET_MODEL_PREFIX", "\"SM-A528\"")
        }
        create("a23") {
            dimension = "phone"
            applicationId = "dev.a23.perflab"
            resValue("string", "app_name", "A23 Perf Lab")
            buildConfigField("String", "TARGET_PHONE", "\"Galaxy A23 5G\"")
            buildConfigField("String", "TARGET_MODEL_PREFIX", "\"SM-A236\"")
        }
    }

    signingConfigs {
        // keystore.properties holds <flavor>.storeFile / storePassword / keyAlias / keyPassword.
        listOf("a52s", "a23").forEach { f ->
            if (keystoreProps.getProperty("$f.storeFile") != null) create(f) {
                storeFile = rootProject.file(keystoreProps.getProperty("$f.storeFile"))
                storePassword = keystoreProps.getProperty("$f.storePassword")
                keyAlias = keystoreProps.getProperty("$f.keyAlias")
                keyPassword = keystoreProps.getProperty("$f.keyPassword")
            }
        }
    }
    productFlavors.all { signingConfigs.findByName(name)?.let { signingConfig = it } }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric downloads its Android runtime jar; use the Google mirror of Maven Central.
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
            it.maxHeapSize = "3g"
            System.getenv("PERFLAB_SHOTS")?.let { d -> it.systemProperty("shots", d) }
        }
    }
    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = true
        // Library versions are pinned to releases that support compileSdk 34 (the phones' final Android versions are 14/15);
        // newer AndroidX releases require compileSdk 35/36.
        disable += "GradleDependency"
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
