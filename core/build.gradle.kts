// Simulation and physics. This module must never depend on Minecraft, Bukkit, Paper or Fabric.
plugins {
    `java-library`
}

// fastutil and Gson are on the class path of both hosts (Paper exposes them through paper-api, Minecraft
// bundles them), unrelocated and in these versions, so neither the plugin jar nor the mod jar carries a copy.
val fastutil = "it.unimi.dsi:fastutil:8.5.18"
val gson = "com.google.code.gson:gson:2.14.0"

dependencies {
    compileOnly(fastutil)
    compileOnly(gson)
    testImplementation(fastutil)
    testImplementation(gson)
}
