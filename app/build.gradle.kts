import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

val captionApiUrl = (
    localProps.getProperty("CAPTION_API_URL")
        ?: System.getenv("CAPTION_API_URL")
        ?: ""
).trim().replace("\"", "\\\"")

android {
    namespace = "com.example.android_image_caption"
    compileSdk = 35

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.example.android_image_caption"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "CAPTION_API_URL", "\"$captionApiUrl\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            manifestPlaceholders["captionCleartext"] = "true"
        }
        release {
            manifestPlaceholders["captionCleartext"] = "false"
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)

    // Network and cancellable asynchronous work.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.11.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    // Desktop native libraries are available only in explicit host integration tests.
    if (providers.environmentVariable("BICAP_TEST_NATIVE_HOST").orNull == "1") {
        testRuntimeOnly("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    }
    testImplementation("com.squareup.okhttp3:mockwebserver:4.11.0")
    testImplementation("org.json:json:20240303")
}
