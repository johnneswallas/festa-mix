pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\..*") } }
    }
}
rootProject.name = "festa-mix"
// O código em comum/ é compilado dentro dos dois: desktop (PC, principal) e app (Android).
include(":desktop")
if (System.getenv("FESTA_SO_PC") != "1") include(":app")
