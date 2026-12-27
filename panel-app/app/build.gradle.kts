import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import java.io.FileInputStream
import java.security.KeyStore

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
}

android {
    namespace = libs.versions.appNamespace.get()

    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = libs.versions.appNamespace.get()
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = libs.versions.versionCode.get().toInt()
        versionName = libs.versions.versionName.get()

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        ndk {
            abiFilters.add("arm64-v8a")
        }
    }

    // 签名配置：优先从环境变量或本地 local.properties 读取
    val localProps = Properties()
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.exists()) {
        FileInputStream(localPropsFile).use { localProps.load(it) }
    }

    val storeFilePath = System.getenv("RELEASE_STORE_FILE") ?: localProps.getProperty("RELEASE_STORE_FILE")
    val storePasswordVal = System.getenv("RELEASE_STORE_PASSWORD") ?: localProps.getProperty("RELEASE_STORE_PASSWORD")
    val keyAliasVal = System.getenv("RELEASE_KEY_ALIAS") ?: localProps.getProperty("RELEASE_KEY_ALIAS")
    val keyPasswordVal = System.getenv("RELEASE_KEY_PASSWORD") ?: localProps.getProperty("RELEASE_KEY_PASSWORD")

    val releaseSigningValuesPresent = !storeFilePath.isNullOrBlank() &&
            !storePasswordVal.isNullOrBlank() &&
            !keyAliasVal.isNullOrBlank() &&
            !keyPasswordVal.isNullOrBlank()
    val releaseKeystoreExists = !storeFilePath.isNullOrBlank() && file(storeFilePath).isFile
    val hasReleaseSigning = releaseSigningValuesPresent && releaseKeystoreExists

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(storeFilePath)
                storePassword = storePasswordVal
                keyAlias = keyAliasVal
                keyPassword = keyPasswordVal
            }
        }
    }

    buildTypes {
        release {
            // 启用 R8 代码压缩与混淆，并同步剪裁未被引用资源
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Fail at packaging time rather than silently producing a release artifact signed
    // with the debug key. Debug variants remain buildable without release secrets.
    tasks.configureEach {
        if ((name.startsWith("package") || name.startsWith("bundle")) && name.endsWith("Release")) {
            doFirst {
                if (!releaseSigningValuesPresent) {
                    throw GradleException("Release signing is required. Set RELEASE_STORE_FILE, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS and RELEASE_KEY_PASSWORD.")
                }
                if (!releaseKeystoreExists) {
                    throw GradleException("Release keystore does not exist or is not a file: $storeFilePath")
                }
                try {
                    KeyStore.getInstance("JKS").apply {
                        FileInputStream(file(storeFilePath!!)).use { stream ->
                            load(stream, storePasswordVal!!.toCharArray())
                        }
                        requireNotNull(getKey(keyAliasVal, keyPasswordVal!!.toCharArray()))
                    }
                } catch (e: Exception) {
                    throw GradleException("Release signing configuration is invalid (keystore, alias or password).", e)
                }
            }
        }
    }

    // 双版本发布：
    // standard —— 精简版，不含本地脚本引擎（不打包 CPython/QuickJS，体积小）
    // full     —— 完整版，包含 JS / Python 本地脚本与运行时依赖管理
    flavorDimensions += "edition"
    productFlavors {
        create("standard") {
            dimension = "edition"
        }
        create("full") {
            dimension = "edition"
        }
    }

    applicationVariants.all {
        if (name.endsWith("Release")) {
            outputs.forEach { output ->
                (output as com.android.build.gradle.internal.api.ApkVariantOutputImpl).outputFileName =
                    "Panel-v${versionName}-${productFlavors.joinToString("-") { it.name }}.apk"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jvmTarget.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jvmTarget.get())
        // Sora TextMate 在 Android 13 以下需要 Java 8+ API 脱糖
        isCoreLibraryDesugaringEnabled = true
    }

    kotlin {
        compilerOptions {
            jvmTarget = JvmTarget.valueOf("JVM_${libs.versions.jvmTarget.get()}")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging.interceptor)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.zstd.jni)
    implementation(libs.sora.editor)
    implementation(libs.sora.editor.textmate)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.ui.tooling)
}

// 本地脚本引擎仅进入 full 变体；standard 不打包 CPython / QuickJS
dependencies {
    "fullImplementation"(project(":core-script"))
}
