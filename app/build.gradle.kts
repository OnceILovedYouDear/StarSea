import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
}

// 作者专用的正式 release keystore 注入入口（本项目 LICENSE 不允许第三方构建或重新签名）。
// 正式发布须通过环境变量（STARSEA_STORE_FILE / STARSEA_STORE_PASSWORD / STARSEA_KEY_ALIAS /
// STARSEA_KEY_PASSWORD）或根目录 keystore.properties（已 .gitignore）提供正式签名密钥；
// 未配置时回退到现有 debug 签名，以兼容 CI 构建门禁与现有构建机覆盖升级。
val keystoreProps = Properties().apply {
    val propsFile = rootProject.file("keystore.properties")
    if (propsFile.exists()) {
        FileInputStream(propsFile).use { load(it) }
    }
}
fun signingValue(envKey: String, propKey: String): String? =
    System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }

val releaseStoreFilePath = signingValue("STARSEA_STORE_FILE", "storeFile")
val releaseStorePassword = signingValue("STARSEA_STORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("STARSEA_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("STARSEA_KEY_PASSWORD", "keyPassword")
val releaseStoreFileObj = releaseStoreFilePath?.let { rootProject.file(it) }
val hasReleaseKeystore = releaseStoreFileObj != null
        && releaseStoreFileObj.exists()
        && releaseStorePassword != null
        && releaseKeyAlias != null
        && releaseKeyPassword != null

android {
    namespace = "com.islandrelay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.islandrelay"
        minSdk = 29
        targetSdk = 34
        versionCode = 33
        versionName = "2.30"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = releaseStoreFileObj
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 正式发布须配置作者专用 release keystore；未提供时回退 debug 签名以兼容 CI 与当前构建机。
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    // v2.17：基线 lintDebug 为 0 errors / 49 warnings，开启 error 阻断；warning 不阻断。
    lint { abortOnError = true; warningsAsErrors = false }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    buildFeatures {
        // CommandServer 用 BuildConfig.DEBUG 在生产包剥离调试/自省指令
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "kotlin/**")
    }
}

dependencies {
    implementation(files("libs/astraisland-sdk-0.1.3.aar"))
    // astraisland-sdk-0.1.3.aar 由 Kotlin 编译（含 Companion / WhenMappings 字节码），
    // 虽本项目 100% Java，但运行期必须带 kotlin-stdlib，否则 SDK 调用 NoClassDefFoundError。
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.1.20")
    compileOnly(files("libs/libxposed-api-102.jar"))
    implementation(files("libs/libxposed-interface-102.jar"))
    testImplementation("junit:junit:4.13.2")
}
