import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.application") version "9.5.3"
    // 仅为将 built-in Kotlin 使用的 KGP 对齐到最新稳定版；本模块不启用 Compose。
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}

val androidNamespace = "http://schemas.android.com/apk/res/android"
val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    .newDocumentBuilder().parse(file("AndroidManifest.xml"))
val app = manifest.documentElement

android {
    namespace = "github.summer_moon.dsh"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = namespace
        // AGP 9 不再允许在 AndroidManifest.xml 声明 SDK 版本。
        minSdk = 30
        targetSdk = 34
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
            java.directories.clear()
            java.directories += "src"
            kotlin.directories.clear()
            kotlin.directories += "src"
            res.directories.clear()
            res.directories += "res"
            assets.directories.clear()
            assets.directories += "assets"
        }
        getByName("test") {
            java.directories.clear()
            java.directories += "tests/lifecycle"
            kotlin.directories.clear()
            kotlin.directories += "tests/lifecycle"
        }
        getByName("androidTest") {
            java.directories.clear()
            java.directories += "tests/androidTest"
            kotlin.directories.clear()
            kotlin.directories += "tests/androidTest"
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



// 性能基准默认不进入普通 JVM 回归；使用 -Pperformance 显式执行并输出 PERF 记录。
val performanceOnly = providers.gradleProperty("performance").isPresent
// Gradle 9 的 JUnit4 运行器不再暴露 Category 过滤 API；这里显式维护基准类清单。
// 标记接口仍用于 IDE 分类和测试内元数据，新增基准类时必须同步此清单。
val performanceBenchmarkClasses = listOf(
    "com.dsh.watchreader.PerformanceBaselineTest",
    "com.dsh.watchreader.ReadingPerformanceTest",
    "com.dsh.watchreader.ShelfPerformanceTest",
    "com.dsh.watchreader.TxtKernelBenchmarkTest",
    "com.dsh.watchreader.TxtStreamingPerformanceTest",
)
tasks.withType<Test>().configureEach {
    filter {
        performanceBenchmarkClasses.forEach { className ->
            if (performanceOnly) {
                includeTestsMatching(className)
            } else {
                excludeTestsMatching(className)
            }
        }
    }
    testLogging {
        if (performanceOnly) showStandardStreams = true
    }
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
    testRuntimeOnly("net.sf.kxml:kxml2:2.3.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.6.4")
}
