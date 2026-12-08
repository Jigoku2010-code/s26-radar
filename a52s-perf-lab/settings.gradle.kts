pluginManagement {
    repositories {
        google()
        // Google-hosted mirror of Maven Central (used first; Maven Central rate-limits shared build hosts)
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google-hosted mirror of Maven Central (used first; Maven Central rate-limits shared build hosts)
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "A52sPerfLab"
include(":app")
