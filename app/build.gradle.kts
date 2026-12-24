plugins {
    id("com.android.application")
}

android {
    namespace = "com.islandrelay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.islandrelay"
        minSdk = 29
        targetSdk = 34
        versionCode = 26
        versionName = "2.23"

        // LSPosed 只从主 dex（classes.dex）加载模块入口类。
        // qqsend 的类必须在同一个 dex 里，否则 QQEntry 会 NoClassDefFoundError，
        // 而 exceptionMode=protective 会把这个异常静默吞掉，表现为"代码从没执行"。
        multiDexKeepFile = file("main-dex-list.txt")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // v2.22：关闭 R8 的「按需保留」提示噪音，保留 mapping 以便线上崩溃栈还原
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 用 debug 签名，保证能直接覆盖安装现有 debug 版（同包名同签名）
            signingConfig = signingConfigs.getByName("debug")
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
    // astraisland-sdk-0.1.3.aar 由 Kotlin 编译（含 $Companion / WhenMappings 字节码），
    // 虽本项目 100% Java，但运行期必须带 kotlin-stdlib，否则 SDK 调用 NoClassDefFoundError。
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.1.20")
    compileOnly(files("libs/libxposed-api-102.jar"))
    implementation(files("libs/libxposed-interface-102.jar"))
    testImplementation("junit:junit:4.13.2")
}
