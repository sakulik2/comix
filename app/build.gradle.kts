import java.util.Properties

plugins {
    id("com.android.application")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// 签名凭据放在被 gitignore 的 keystore.properties 里，不进源码。
// 文件缺失时 release 仍可构建，只是不签名 —— CI 和别人 clone 后都不会因此挂掉。
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

// 手动注册 testClasses 任务桩
// 现代 AGP 已经剥离了此任务，但部分 IDE 插件依然会调用它
tasks.register("testClasses") {
    group = "verification"
    description = "Stub for missing testClasses task in modern AGP versions"
}

android {
    namespace = "xyz.sakulik.comic"
    compileSdk = 37

    defaultConfig {
        applicationId = "xyz.sakulik.comic"
        minSdk = 26
        targetSdk = 34
        versionCode = 25
        versionName = "1.9.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        
        ndk {
            abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a"))
        }
    }

    signingConfigs {        if (keystoreProperties.containsKey("storeFile")) {
            create("release") {
                // 绝对路径直接用，相对路径按仓库根目录解析
                val configuredStore = File(keystoreProperties.getProperty("storeFile"))
                storeFile = if (configuredStore.isAbsolute) {
                    configuredStore
                } else {
                    rootProject.file(configuredStore)
                }
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    testOptions {
        unitTests {
            // Robolectric 需要合并后的资源与 manifest 才能启动 Android 运行时
            isIncludeAndroidResources = true
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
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
    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // 由 values-* 目录自动生成 locale_config.xml
        // Android 13+ 的系统设置会据此显示应用语言面板
        generateLocaleConfig = true
    }

    packaging {
        jniLibs {
            // 解决第三方 JNI 库无法进行二次 strip 的编译警告
            keepDebugSymbols.add("**/libandroidx.graphics.path.so")
            keepDebugSymbols.add("**/lib7-Zip-JBinding.so")
            keepDebugSymbols.add("**/libdatastore_shared_counter.so")
        }
    }
}

// 直接遍历所有 Kotlin 编译任务，强制注入 JVM 目标
// 这样即使 android { ... } 闭包不识别 kotlinOptions，这里也能生效
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.11.0")


    // 图片加载
    implementation("io.coil-kt:coil-compose:2.7.0")

    // CBR 解析库
    implementation("com.github.junrar:junrar:8.1.2")
    // 对于 RAR5 (CBR v5) 的原生 JNI 桥接支持
    implementation("com.github.omicronapps:7-Zip-JBinding-4Android:Release-16.02-2.03")

    // 携程
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Room 数据库
    val roomVersion = "2.8.4"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // DocumentFile 增强
    implementation("androidx.documentfile:documentfile:1.1.0")

    // DataStore (用于代替 SharedPreferences 存储 API Key)
    implementation("androidx.datastore:datastore-preferences:1.2.1")

    // Retrofit & OkHttp (双源联网底层框架)
    implementation("com.squareup.retrofit2:retrofit:3.0.0")
    implementation("com.squareup.retrofit2:converter-gson:3.0.0")
    implementation("com.squareup.okhttp3:okhttp:5.4.0")
    implementation("com.squareup.okhttp3:logging-interceptor:5.4.0")

    // ==== 跨进程后台工作架构 ====
    implementation("androidx.work:work-runtime-ktx:2.11.2")

    // ==== Jetpack Navigation Compose 与类型安全防脱序列化 ====
    implementation("androidx.navigation:navigation-compose:2.9.8")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    // ==== XML 解析 (ComicInfo.xml) ====
    implementation("org.simpleframework:simple-xml:2.7.1") {
        exclude(group = "stax", module = "stax-api")
        exclude(group = "xpp3", module = "xpp3")
    }

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // 测试桩依赖（恢复此部分以防 AS 触发 testClasses 任务抛错）
    testImplementation("junit:junit:4.13.2")
    // Robolectric 让 Android 的 XmlPullParser / ContentResolver 在 JVM 测试里可用，
    // 用来覆盖 ComicInfo.xml 解析与 SAF 查找，无需模拟器
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}

ksp {
    arg("room.generateKotlin", "true")
    arg("room.schemaLocation", "$projectDir/schemas")
}
