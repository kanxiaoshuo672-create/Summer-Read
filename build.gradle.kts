import javax.xml.parsers.DocumentBuilderFactory

plugins {
    id("com.android.application") version "8.12.3"
    id("org.jetbrains.kotlin.android") version "2.2.21"
}

val androidNamespace = "http://schemas.android.com/apk/res/android"
val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    .newDocumentBuilder().parse(file("AndroidManifest.xml"))
val app = manifest.documentElement
val sdk = manifest.getElementsByTagName("uses-sdk").item(0) as org.w3c.dom.Element

android {
    namespace = "github.summer_moon.dsh"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = namespace
        minSdk = sdk.getAttributeNS(androidNamespace, "minSdkVersion").toInt()
        targetSdk = sdk.getAttributeNS(androidNamespace, "targetSdkVersion").toInt()
        versionCode = app.getAttributeNS(androidNamespace, "versionCode").toInt()
        versionName = app.getAttributeNS(androidNamespace, "versionName")
        testInstrumentationRunner = "com.dsh.watchreader.DeviceSmokeRunner"
    }

    flavorDimensions += "icon"
    productFlavors {
        create("standard") { dimension = "icon" }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.setSrcDirs(listOf("src"))
            res.setSrcDirs(listOf("res"))
            assets.setSrcDirs(listOf("assets"))
        }
        getByName("androidTest") {
            java.setSrcDirs(listOf("tests/androidTest"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Material / AndroidX 自带几十种语言，只保留中文和英文。
    androidResources {
        localeFilters += listOf("zh", "en")
    }

    // 正式包裁剪代码与资源：未裁剪时 8.9 起约 12.6 MiB，裁剪后约 1.6 MiB。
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

    // 既有 lint 告警收入基线，完整 lint 进入 CI；新问题仍会阻断。
    lint {
        baseline = file("lint-baseline.xml")
    }

    // 压缩 dex：包更小，代价是安装/首次加载多解压一次。
    packaging {
        dex {
            useLegacyPackaging = true
        }
    }
}

kotlin {
    sourceSets.named("main") { kotlin.srcDir("src") }
    sourceSets.named("test") { kotlin.srcDir("tests/lifecycle") }
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":btcore"))
    implementation(files("libs/zxing-core.jar"))
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.activity:activity:1.8.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.6.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.6.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.6.4")
}
