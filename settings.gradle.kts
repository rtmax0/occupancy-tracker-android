pluginManagement {
    repositories {
        if (providers.environmentVariable("OCCUPANCY_MAVEN_REPOS").orNull == "cn") {
            maven("https://repo.huaweicloud.com/repository/maven/") {
                name = "HuaweiCloudPlugins"
            }
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (providers.environmentVariable("OCCUPANCY_MAVEN_REPOS").orNull == "cn") {
            maven("https://repo.huaweicloud.com/repository/maven/") {
                name = "HuaweiCloudDependencies"
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "occupancy-tracker-android"
include(":app")
