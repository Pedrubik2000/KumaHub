// Standalone build (tests). In kumapie and kumahon this folder is a git submodule included as `:kumahub`,
// and the app's own settings and Kotlin plugin are used instead.
pluginManagement {
    repositories { mavenCentral(); gradlePluginPortal() }
    plugins { kotlin("jvm") version "2.4.20" }
}
dependencyResolutionManagement { repositories { mavenCentral() } }
rootProject.name = "kumahub"
