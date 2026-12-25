import java.io.FileInputStream
import java.util.Properties
import org.gradle.api.GradleException

plugins {
    id("com.android.application")
}

// 发布签名 keystore 配置（严禁将密钥文件提交至仓库）。
// 支持通过环境变量（ASTRALSHORE_STORE_FILE / ASTRALSHORE_STORE_PASSWORD / ASTRALSHORE_KEY_ALIAS /
// ASTRALSHORE_KEY_PASSWORD，向下兼容 STARSEA_*）或本地 .keystore/keystore.properties / 根目录
// keystore.properties（均已 .gitignore）注入 release 签名密钥；
// 未配置时默认回退 debug 签名以便开源社区与 CI 验证 R8 混淆构建，传 -PstrictReleaseSigning=true 可强制阻断。
val keystoreProps = Properties().apply {
    val candidates = listOf(
        rootProject.file(".keystore/keystore.properties"),
        rootProject.file("keystore.properties")
    )
    for (propsFile in candidates) {
        if (propsFile.exists()) {
            FileInputStream(propsFile).use { load(it) }
            break
        }
    }
}
fun signingValue(primaryEnv: String, legacyEnv: String, propKey: String): String? =
    System.getenv(primaryEnv)?.takeIf { it.isNotBlank() }
        ?: System.getenv(legacyEnv)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }

val releaseStoreFilePath = signingValue("ASTRALSHORE_STORE_FILE", "STARSEA_STORE_FILE", "storeFile")
val releaseStorePassword = signingValue("ASTRALSHORE_STORE_PASSWORD", "STARSEA_STORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("ASTRALSHORE_KEY_ALIAS", "STARSEA_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("ASTRALSHORE_KEY_PASSWORD", "STARSEA_KEY_PASSWORD", "keyPassword")
val releaseStoreFileObj = releaseStoreFilePath?.let { rootProject.file(it) }
val hasReleaseKeystore = releaseStoreFileObj != null
        && releaseStoreFileObj.exists()
        && releaseStorePassword != null
        && releaseKeyAlias != null
        && releaseKeyPassword != null
val strictReleaseSigning = project.findProperty("strictReleaseSigning")
    ?.toString()
    ?.equals("true", ignoreCase = true) == true

android {
    namespace = "com.islandrelay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.islandrelay"
        minSdk = 29
        // 有意维持 targetSdk 34 以保持 ColorOS Android 15/17 下 FGS 保活与后台拉起兼容行为一致
        @Suppress("ExpiredTargetSdkVersion")
        targetSdk = 34
        versionCode = 41
        versionName = "2.38"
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
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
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
            vcsInfo {
                include = false
            }
            // 正式发布可配置自定义 release keystore（传 -PstrictReleaseSigning=true 强制阻断未签名）；
            // 未配置时默认回退 debug 签名并警告，便于社区与 CI 直接执行 assembleRelease 验证 R8。
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else if (strictReleaseSigning) {
                throw GradleException(
                    "strictReleaseSigning=true requires a valid release keystore via ASTRALSHORE_* (or STARSEA_*) env vars or keystore.properties."
                )
            } else {
                logger.warn(
                    "Astralshore: release keystore not configured; falling back to debug signing " +
                        "(set ASTRALSHORE_* env vars or keystore.properties and pass -PstrictReleaseSigning=true for signed releases)."
                )
                signingConfigs.getByName("debug")
            }
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // 开启 error 阻断；warning 不阻断（CI 会在 lintDebug 后汇总输出 errors/warnings 计数以跟踪退化）。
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
    // astraisland-sdk-0.1.3.aar 由 Kotlin 2.2.0 编译（含 Companion / WhenMappings 字节码），
    // 虽本项目 100% Java，但运行期必须带同版本 kotlin-stdlib，否则 SDK 调用 NoClassDefFoundError 或 R8 元数据告警。
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.2.0")
    compileOnly(files("libs/libxposed-api-102.jar"))
    implementation(files("libs/libxposed-interface-102.jar"))
    testImplementation("junit:junit:4.13.2")
}
