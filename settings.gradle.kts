// Maven Central answers GitHub Actions runners with "429 Too Many Requests" now and then. On CI, Google's
// mirror of Maven Central is asked first; Central itself stays as the fallback.
val centralMirror = System.getenv("CI") != null

pluginManagement {
    repositories {
        if (System.getenv("CI") != null) {
            maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "centralMirror" }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    // node-gradle registers its own Node.js distribution repository in :nexonet-web.
    repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
    repositories {
        if (centralMirror) {
            maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "centralMirror" }
        }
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
