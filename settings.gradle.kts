pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    // node-gradle registers its own Node.js distribution repository in :nexonet-web.
    repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/") {
            name = "papermc"
        }
    }
}

rootProject.name = "nexonet"

include(
    "nexonet-protocol",
    "nexonet-api",
    "nexonet-bridge",
    "nexonet-web",
    "nexonet-node",
)
