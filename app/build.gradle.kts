plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// 解密相关实现（数据库解密、口令派生、加密表情解码）不随开源仓库分发：
// 本地存在 app/src/private 时优先使用私有实现，否则回退到 app/src/stub 中的占位实现。
val privateMainDir = file("src/private/java")
val privateTestDir = file("src/privateTest/java")
val hasPrivateModule = privateMainDir.isDirectory && privateMainDir.walkTopDown().any { it.isFile }
val hasPrivateTests = hasPrivateModule && privateTestDir.isDirectory && privateTestDir.walkTopDown().any { it.isFile }

android {
    namespace = "com.wetrace.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.wetrace.app"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    androidResources {
        localeFilters += setOf("zh", "en")
    }

    buildTypes {
        release {
            optimization {
                enable = true
                keepRules {
                    includeDefault = true
                }
            }
            isShrinkResources = true
            // 本机侧载：与 debug 使用同一签名，方便直接安装与覆盖升级。
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }

    sourceSets {
        getByName("main").apply {
            val dirs = listOf("src/main/java", if (hasPrivateModule) "src/private/java" else "src/stub/java")
            java.directories.apply { clear(); addAll(dirs) }
            kotlin.directories.apply { clear(); addAll(dirs) }
        }
        getByName("test").apply {
            val dirs = buildList {
                add("src/test/java")
                if (hasPrivateTests) add("src/privateTest/java")
            }
            java.directories.apply { clear(); addAll(dirs) }
            kotlin.directories.apply { clear(); addAll(dirs) }
            val resDirs = buildList {
                add("src/test/resources")
                if (hasPrivateTests) add("src/privateTest/resources")
            }
            resources.directories.apply { clear(); addAll(resDirs) }
        }
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    // 微信语音为 SILK v3 编码，MediaPlayer 无法直接播放，内置 SILK 解码原生库（含 arm64-v8a / armeabi-v7a / x86 / x86_64）。
    implementation(files("libs/silkdecoder.aar"))

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
