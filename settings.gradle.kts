pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url =
                uri("https://raw.githubusercontent.com/Android-Mods-Tools/xposed-runtime-kit/maven")
        }
    }
}

rootProject.name = "AccessibilityKeeper"

include(":app")
