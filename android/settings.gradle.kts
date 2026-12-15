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
                url = uri("https://jitpack.io")
                // JitPack builds arbitrary GitHub tags on demand; restrict it to
                // com.github.* groups so it can never shadow androidx/google/etc.
                content { includeGroupByRegex("com\\.github\\..*") }
            }
        }
    }

rootProject.name = "MeloX-Android"
include(":app")
include(":hidden-api")
include(":baselineprofile")
include(":innertube")
