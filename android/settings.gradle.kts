pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        // NewPipeExtractor (и его nanojson) публикуются только через JitPack
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\.[Tt]eam[Nn]ew[Pp]ipe.*") } }
    }
}
rootProject.name = "RadioFillDL"
include(":app")
