pluginManagement {
    repositories {
        if (System.getenv("ESPEJO_MAVEN") != null) maven(System.getenv("ESPEJO_MAVEN"))
        google(); mavenCentral(); gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (System.getenv("ESPEJO_MAVEN") != null) maven(System.getenv("ESPEJO_MAVEN"))
        google(); mavenCentral()
    }
}
rootProject.name = "IaraServidor"
include(":app")
