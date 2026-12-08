import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinCompose)
}

val releaseStore = rootProject.file("signing/release.jks")
val releasePassFile = rootProject.file("signing/release.pass")

android {
    namespace = "github.summer_moon.dsh"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "github.summer_moon.dsh"
        minSdk = 30
        targetSdk = 36
        versionCode = 72
        versionName = "9.0"
    }

    signingConfigs {
        if (releaseStore.exists() && releasePassFile.exists()) {
            create("release") {
                storeFile = releaseStore
                storePassword = releasePassFile.readText().trim()
                keyAlias = "watch"
                keyPassword = releasePassFile.readText().trim()
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingConfigs.findByName("release") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/AL2.0",
            "META-INF/LGPL2.1",
            "META-INF/*.kotlin_module",
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform(libs.composeBom))
    implementation(libs.composeUi)
    implementation(libs.composeUiGraphics)
    implementation(libs.composeUiText)
    implementation(libs.composeFoundation)
    implementation(libs.composeMaterial3)
    implementation(libs.composeRuntime)
    implementation(libs.activityCompose)
    implementation(libs.lifecycleRuntimeCompose)
    implementation(libs.lifecycleViewModelCompose)
    implementation(libs.navigationCompose)
    implementation(libs.coroutinesAndroid)
    implementation(files("libs/zxing-core.jar"))
}
