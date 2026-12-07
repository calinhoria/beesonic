pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // NewPipeExtractor, patched as in tv-dlna (newpipe-patch) so it runs on older TV boxes.
        maven { url = uri("localrepo"); content { includeGroup("com.github.TeamNewPipe") } }
        maven { url = uri("https://jitpack.io"); content { includeGroup("com.github.TeamNewPipe") } }
    }
}
rootProject.name = "BeeSonicTV"
include(":app")
