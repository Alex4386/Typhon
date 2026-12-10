pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/") // Fabric Loom
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "typhon"

include("core")
include("server-bukkit")
include("fabric")
