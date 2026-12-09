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
        create("hua") { dimension = "icon" }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.setSrcDirs(listOf("src"))
            res.setSrcDirs(listOf("res"))
            assets.setSrcDirs(listOf("assets"))
        }
        getByName("hua") {
            val overlay = providers.environmentVariable("DSH_HUA_RES").orNull
                ?: "${System.getProperty("user.home")}/.local/share/summer-read/hua/res"
            res.setSrcDirs(listOf(overlay))
        }
        getByName("androidTest") {
            java.setSrcDirs(listOf("tests/androidTest"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    sourceSets.named("main") { kotlin.srcDir("src") }
    sourceSets.named("test") { kotlin.srcDir("tests/lifecycle") }
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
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
