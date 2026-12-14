pluginManagement {
    repositories {
        // The Plugin Portal redirects Central artifacts back to Maven Central. Resolve them from the mirror first.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
    }
}

rootProject.name = "manga-happiness"
include(":backend:domain", ":backend:application", ":backend:infrastructure", ":backend:server")
