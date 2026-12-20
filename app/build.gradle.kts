plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// 出厂默认上游服务器地址，构建时通过 -Poccupancy.defaultServerUrl=... 注入；为空表示等待用户配置。
val defaultServerUrl = providers.gradleProperty("occupancy.defaultServerUrl").orElse("").get()
// 仅 debug 构建可通过 -Poccupancy.allowFakeDetector=true 启用模拟检测器，其数据永不上报。
val allowFakeDetector = providers.gradleProperty("occupancy.allowFakeDetector").orElse("false").get().toBoolean()
val sadpSdk = layout.projectDirectory.dir("sadp-sdk")
val hasSadpSdk = sadpSdk.file("sadp.jar").asFile.isFile

android {
    namespace = "cn.vvip.occupancytracker"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "cn.vvip.occupancytracker"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        buildConfigField("String", "DEFAULT_SERVER_URL", "\"${defaultServerUrl}\"")
        buildConfigField("boolean", "ALLOW_FAKE_DETECTOR", "false")
        buildConfigField("boolean", "ALLOW_CLEARTEXT_UPSTREAM", "false")
        manifestPlaceholders["usesCleartextTraffic"] = "false"

        ndk {
            // arm64-v8a 为 RK3568 首选；armeabi-v7a 兼容 32 位用户态固件；x86_64 仅用于模拟器。
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                // CMake 只在配置阶段检查 RKNN 运行库是否存在；把检查结果作为参数传入，
                // 运行库后补时才会重新配置，否则 occupancy_rknn 会沿用旧的桩实现。
                arguments += "-DOCCUPANCY_RKNN_RUNTIME_FETCHED=" +
                    file("src/main/jniLibs/arm64-v8a/librknnrt.so").isFile
            }
        }
    }

    buildTypes {
        debug {
            // 开发环境允许 http:// 上游（本地 mock 服务器），并可显式启用模拟检测器。
            buildConfigField("boolean", "ALLOW_FAKE_DETECTOR", allowFakeDetector.toString())
            buildConfigField("boolean", "ALLOW_CLEARTEXT_UPSTREAM", "true")
            manifestPlaceholders["usesCleartextTraffic"] = "true"
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets.named("main") {
        kotlin.directories += if (hasSadpSdk) "src/sadp/kotlin" else "src/withoutSadp/kotlin"
        if (hasSadpSdk) {
            jniLibs.directories += "sadp-sdk/jni"
            assets.directories += "sadp-sdk/assets"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            // librknnrt.so 为厂商预编译库，保持原样打包。
            keepDebugSymbols += "**/librknnrt.so"
            keepDebugSymbols += listOf("**/libsadp.so", "**/libcrypto.so", "**/libssl.so")
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Robolectric 默认注入的 Conscrypt 会破坏同一 JVM 内普通单元测试的 JCE（HMAC）。
                it.systemProperty("robolectric.conscryptMode", "OFF")
            }
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    if (hasSadpSdk) implementation(files(sadpSdk.file("sadp.jar")))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.onnxruntime.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    // 仅用于 JVM 单元测试中以真实模型验证后处理；与 onnxruntime-android 的 Java API 相同。
    testImplementation(libs.onnxruntime.jvm)
}
