plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.zhilu.space"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.zhilu.space"
        // minSdk 26：直接使用 java.time（学习日历按自然日聚合），免去 desugaring 配置
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 视频文件的真实下载地址前缀（Mock 后端只"模拟"业务接口，视频流本身需要一个能访问的地址）。
        // 默认使用本机下载的 MIT 课程，经 tools/media_server.py 和 adb reverse 提供给模拟器。
        // 可用 -PmediaBaseUrl=https://your-host/ 覆盖；文件名与 assets/courses/mit_6_006_s20/catalog.json 一致。
        val mediaBaseUrl = providers.gradleProperty("mediaBaseUrl").orElse("http://127.0.0.1:8000/").get()
        require(mediaBaseUrl.startsWith("http://") || mediaBaseUrl.startsWith("https://"))
        buildConfigField("String", "MEDIA_BASE_URL", "\"${mediaBaseUrl.trimEnd('/')}/\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // 独立安装、不可调试，复用 release 配置；日常 debug 包与用户数据不受测试影响。
        create("benchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".benchmark"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += "release"
        }
    }
    testBuildType = "benchmark"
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
}

// 用报告确认组件稳定性和跳过能力；只在显式分析构建时开启，不更改编译优化策略。
composeCompiler {
    if (providers.gradleProperty("composeReports").orNull == "true") {
        reportsDestination = layout.buildDirectory.dir("compose-reports")
        metricsDestination = layout.buildDirectory.dir("compose-reports")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)

    // Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.coil.compose)
    debugImplementation(libs.compose.ui.tooling)
    // 与当前 Compose 1.7.x 兼容的函数级系统追踪，仅进入独立 benchmark 包。
    "benchmarkImplementation"("androidx.compose.runtime:runtime-tracing:1.0.0-beta01")
    "benchmarkImplementation"("androidx.tracing:tracing-perfetto:1.0.0")
    "benchmarkImplementation"("androidx.tracing:tracing-perfetto-binary:1.0.0")

    // Lifecycle / Navigation
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.process) // ProcessLifecycleOwner：判断 App 是否在前台（学习时长防刷）
    implementation(libs.navigation.compose)

    // 协程
    implementation(libs.coroutines.android)

    // Room + FTS5（bundled SQLite）
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.sqlite.bundled)
    ksp(libs.room.compiler)

    // ExoPlayer（Media3）
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.database)

    // WorkManager
    implementation(libs.work.runtime)

    // 网络
    implementation(libs.retrofit)
    implementation(libs.retrofit.gson)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)

    // Paging3
    implementation(libs.paging.runtime)
    implementation(libs.paging.compose)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.coroutines.test)
    androidTestImplementation(libs.okhttp.mockwebserver)
}
