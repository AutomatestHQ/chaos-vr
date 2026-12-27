// SPDX-License-Identifier: MIT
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

rootProject.name = "chaos-vr"

include(
    ":app",
    ":core-vr",
    ":core-optics",
    ":core-media",
    ":core-depth",
    ":core-worlds",
    ":core-safety",
    ":core-copilot"
)
