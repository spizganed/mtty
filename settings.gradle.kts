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

rootProject.name = "mtty"
include(":app", ":glide", ":kit", ":term")
project(":glide").projectDir = file("packages/glide")
project(":kit").projectDir = file("packages/kit")
project(":term").projectDir = file("packages/term")
