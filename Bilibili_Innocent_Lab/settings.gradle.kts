pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content { excludeGroup("io.github.jichuo1.meguviz") }
        }
        mavenCentral()
        maven("https://api.xposed.info/")
        maven("https://jitpack.io/") {
            content {
                includeGroup("com.github.Kyant0")
            }
        }
    }
}

plugins {
    id("com.highcapable.gropify") version "1.0.2"
}

gropify {
    rootProject {
        common {
            isEnabled = false
        }
    }
}

rootProject.name = "Bilibili_Innocent_Lab"

include(":app")
include(":plugin-api", ":core-settings-schema", ":core-agent-protocol", ":host-test-fixtures")

// P2-07 opt-in: the Macrobenchmark / Baseline Profile producer exists only when requested with
// -PinnocentLab.baselineProfile=true (see baselineprofile/README.md). Default and CI builds do not
// include the module, resolve its dependencies or load the androidx.baselineprofile plugin.
if (providers.gradleProperty("innocentLab.baselineProfile").orNull == "true") {
    include(":baselineprofile")
}

// Official standalone plugin subprojects are opt-in so core :app CI/lint/release gates never
// evaluate plugin CMake/AAR/DEX packaging tasks unless -PinnocentLab.includeMediaPlugins=true is passed.
if (providers.gradleProperty("innocentLab.includeMediaPlugins").orNull == "true") {
    include(
        ":plugins:audio-ort",
        ":plugins:frame-rife",
        ":plugins:comment-classifier",
        ":plugins:comment-visibility",
        ":plugins:sponsorblock",
        ":plugins:visual-sr-cls"
    )
}

// Explicit development override; normal builds keep the official Maven artifacts.
providers.gradleProperty("lumen.sourceDir").orNull?.let { sourceDir ->
    includeBuild(file(sourceDir)) {
        dependencySubstitution {
            for (artifact in listOf("lumen-engine", "lumen-motion", "lumen-controls")) {
                substitute(module("io.github.jichuo1:$artifact"))
                    .using(project(":$artifact"))
            }
        }
    }
}
