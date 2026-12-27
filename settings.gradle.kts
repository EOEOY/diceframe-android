pluginManagement {
    repositories {
        google()
        maven { url = uri("https://chaquo.com/maven") }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven { url = uri("https://chaquo.com/maven") }
        mavenCentral()
    }
}

rootProject.name = "diceframe-android"
include(":app")
