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
    }
}

rootProject.name = "Rufid"
include(":app")
include(":libusboid-core")
project(":libusboid-core").projectDir = file("vendor/libusboid/libusboid-core")
include(":libusboid-android")
project(":libusboid-android").projectDir = file("vendor/libusboid/libusboid-android")

