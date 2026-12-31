plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.dsh.link"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "github.summer_moon.link"
        minSdk = 29
        targetSdk = 34
        versionCode = 9
        versionName = "2027010103"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    lint {
        baseline = file("lint-baseline.xml")
    }

    packaging {
        dex { useLegacyPackaging = true }
    }

    androidResources {
        localeFilters += listOf("zh", "en")
    }
}


dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation(project(":btcore"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity:1.8.0")

    implementation("androidx.compose.runtime:runtime:1.9.0")
    implementation("androidx.compose.ui:ui:1.8.2")
    implementation("androidx.compose.foundation:foundation:1.8.1")
    implementation("androidx.compose.material3:material3:1.5.0-alpha01")
}
