rootProject.name = "hoard-kv"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

include(":hoard", ":hoard-bench")

// The CLI doubles as this repository's sample app, so it lives under sample/.
include(":hoard-cli")
project(":hoard-cli").projectDir = file("sample")
