// 工程级设置：统一声明插件与依赖仓库
pluginManagement {
    repositories {
        // Android 相关插件从 Google 仓库解析
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        // Kotlin 等通用插件从 Maven Central 解析
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // 禁止各模块自行添加仓库，保证依赖来源统一
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "MMMIKUUU"
include(":app")
