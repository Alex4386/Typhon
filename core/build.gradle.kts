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

// The ordinary tests run in parallel forks (Gradle spreads them by class). Tests that measure wall-clock time
// (tagged "benchmark" or "timing") would measure the other forks, so they run in their own task, one at a time,
// after the parallel tests. Simulations that take minutes are tagged "long" and run in their own task too, so the
// everyday `test` stays short. `check` and `build` run all three.
val timingTags = arrayOf("benchmark", "timing")
val longTag = "long"

tasks.test {
    useJUnitPlatform { excludeTags(*timingTags, longTag) }
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
}

val longTest = tasks.register<Test>("longTest") {
    description = "Runs the long simulation tests (tagged \"long\") in parallel forks."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags(longTag)
        excludeTags(*timingTags)
    }
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    mustRunAfter(tasks.test)
}

val timing = tasks.register<Test>("timing") {
    description = "Runs the benchmarks and the tests that assert wall-clock time, alone and one at a time."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags(*timingTags) }
    maxParallelForks = 1
    mustRunAfter(tasks.test, longTest)
}

tasks.check { dependsOn(longTest, timing) }
