pluginManagement {
    includeBuild("kit/build-logic") { name = "funekit-logic" }
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "funeplayer"
include(":codec")
include(":state", ":ui", ":artist", ":wire", ":engine", ":client", ":app", ":baselineprofile", ":netease", ":youtube")
includeBuild("kit")
