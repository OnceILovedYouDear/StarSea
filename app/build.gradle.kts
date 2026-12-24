import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
}

// 可选的自签名配置。
// 若仓库根目录存在 keystore.properties，则用它签名；否则回落到 debug 签名，
// 保证「克隆下来就能直接 assembleRelease」而不需要任何私钥。
// keystore.properties 已被 .gitignore 排除，不会进版本库。
//
// keystore.properties 示例：
//   storeFile=my-release.jks
//   storePassword=******
//   keyAlias=mykey
//   keyPassword=******
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        FileInputStream(keystorePropsFile).use { load(it) }
    }
}
val hasCustomKeystore = keystoreProps.getProperty("storeFile") != null

android {
    namespace = "com.islandrelay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.islandrelay"
        minSdk = 29
        targetSdk = 34
        versionCode = 31
        versionName = "2.28"

        // LSPosed 只从主 dex（classes.dex）加载模块入口类。
        // qqsend 的类必须在同一个 dex 里，否则 QQEntry 会 NoClassDefFoundError，
        // 而 exceptionMode=protective 会把这个异常静默吞掉，表现为「代码从没执行」。
        multiDexKeepFile = file("main-dex-list.txt")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 自签名通道：有 keystore.properties 就用它，没有就不注册（release 回落 debug 签名）。
    signingConfigs {
        if (hasCustomKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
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
            // 优先用自签名；没有配置时回落 debug 签名（可直接覆盖安装现有版本）。
            // 注意：换签名后无法覆盖安装旧版，必须先卸载。
            signingConfig = if (hasCustomKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    // v2.17：基线 lintDebug 为 0 errors / 49 warnings，开启 error 阻断；warning 不阻断。
    lint { abortOnError = true; warningsAsErrors = false }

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
