// Root project: nothing to build here; the modules are listed in settings.gradle.kts.
subprojects {
    group = "me.alex4386.typhon"

    repositories {
        mavenCentral()
    }

    plugins.withType<JavaPlugin> {
        tasks.withType<JavaCompile>().configureEach {
            options.release = 25
            options.encoding = "UTF-8"
        }
        dependencies {
            "testImplementation"("org.junit.jupiter:junit-jupiter:5.11.3")
            "testRuntimeOnly"("org.junit.platform:junit-platform-launcher:1.11.3")
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
        }
        // after the module's own script, so that its forks are known
        afterEvaluate {
            tasks.withType<Test>().configureEach { maxHeapSize = testHeap(maxParallelForks) }
        }
    }
}

// A test JVM gets an even share of half the machine's memory, at least 512 MB and at most 4 GB.
fun testHeap(forks: Int): String {
    val physical = (java.lang.management.ManagementFactory.getOperatingSystemMXBean()
            as? com.sun.management.OperatingSystemMXBean)?.totalMemorySize ?: 0L
    if (physical <= 0L) return "512m"
    val mb = physical / 2 / forks.coerceAtLeast(1) / (1L shl 20)
    return "${mb.coerceIn(512L, 4096L)}m"
}
