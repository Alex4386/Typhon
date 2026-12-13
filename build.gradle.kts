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
            tasks.withType<Test>().configureEach {
                maxParallelForks = maxParallelForks.coerceAtMost(testForksThatFit())
                maxHeapSize = testHeap(maxParallelForks)
            }
        }
    }
}

// A test JVM gets an even share of half the machine's memory, at least 512 MB and at most 4 GB.
// Where half the memory does not give every fork 512 MB, fewer forks run.
fun physicalMemoryMb(): Long {
    val physical = (java.lang.management.ManagementFactory.getOperatingSystemMXBean()
            as? com.sun.management.OperatingSystemMXBean)?.totalMemorySize ?: 0L
    return physical / (1L shl 20)
}

fun testForksThatFit(): Int {
    val mb = physicalMemoryMb()
    return if (mb <= 0L) 1 else (mb / 2 / 512).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

fun testHeap(forks: Int): String {
    val mb = physicalMemoryMb()
    if (mb <= 0L) return "512m"
    return "${(mb / 2 / forks.coerceAtLeast(1)).coerceIn(512L, 4096L)}m"
}
