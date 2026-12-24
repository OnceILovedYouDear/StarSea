pluginManagement {
    repositories {
        // v2.29：官方源优先，国内镜像只作加速兜底。
        // 2026-12-24 CI 失败根因：aliyun 排在第一位且返回 502，Gradle 会把该仓库
        // 整个禁用（"Repository maven is disabled due to earlier error"），后面的
        // google()/mavenCentral() 因此根本没被尝试，构建直接失败。
        // 官方源在前：即使镜像挂了，也能回落到可用源。
        google()
        mavenCentral()
        gradlePluginPortal()
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
    }
}
rootProject.name = "IslandRelay"
include(":app")
