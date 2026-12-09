// Configures the Android app module, build variants, and dependencies.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.sandesh"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.sandesh"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0-beta.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val invitationPreview = providers.gradleProperty("SANDESH_ENABLE_INVITATION_PREVIEW")
            .map { it.equals("true", ignoreCase = true) }
            .orElse(false)
        buildConfigField("boolean", "ENABLE_INVITATION_PREVIEW", invitationPreview.get().toString())
    }

    buildTypes {
        release {
            manifestPlaceholders["sandeshBackendOrigin"] = providers.gradleProperty("SANDESH_BACKEND_ORIGIN")
                .orElse("https://sandesh.plutosafe.in")
                .get()
                .trim()
                .trimEnd('/')
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        // Expose BuildConfig.DEBUG for the network diagnostics.
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.signalr)
    implementation(libs.okhttp)
    implementation(libs.maplibre.android.opengl)
    implementation(libs.play.services.location)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
