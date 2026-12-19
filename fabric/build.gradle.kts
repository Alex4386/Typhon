import java.util.zip.ZipFile

// The Fabric mod: hosts the core on the integrated or dedicated server and draws its state on the client.
// Minecraft 26.x ships unobfuscated, so this is the non-remapping Loom plugin without mappings,
// as in FabricMC/fabric-example-mod (branch 26.3).
plugins {
    id("net.fabricmc.fabric-loom") version "1.19.7"
}

base.archivesName = "typhon-fabric"

repositories {
    maven("https://maven.terraformersmc.com/releases/") // ModMenu
    maven("https://maven.nucleoid.xyz/") { content { includeGroup("eu.pb4") } } // polymer-virtual-entity
}

loom {
    splitEnvironmentSourceSets()

    mods {
        register("typhon") {
            sourceSet(sourceSets["main"])
            sourceSet(sourceSets["client"])
        }
    }
}

// Game tests in src/gametest run on a headless server; `check` (and so `build`) runs them as runGameTest.
// Assets and data of the mod's blocks are generated (runDatagen, on the client: models need it) into
// src/main/generated, which is committed and part of the resources.
fabricApi {
    configureTests {
        createSourceSet = true
        modId = "typhon-test"
        enableClientGameTests = false
    }
    configureDataGeneration {
        client = true
    }
}

// A dedicated server is in vanilla-compatibility mode by default. runGameTest runs with the mod's
// blocks registered (and tests what the mode writes by switching core's writes to the stand-ins);
// runGameTestVanillaCompat runs the same tests in the mode, where no typhon: block exists.
//
// Each run starts from a new world: the tests leave state in their dimensions (the magma of a deleted
// volcano, tephra still to land, deposits) that the next run's volcanoes would take up. inherit()
// does not copy the run directory, so the second run gets its own one here, not loom's default "run".
afterEvaluate {
    val gameTest = loom.runs.getByName("gameTest")
    val vanillaCompat = loom.runs.create("gameTestVanillaCompat") {
        inherit(gameTest)
        runDir("build/run/gameTestVanillaCompat")
        vmArg("-Dtyphon.vanillaCompatibility=true")
    }
    gameTest.vmArg("-Dtyphon.vanillaCompatibility=false")
    for ((task, run) in listOf("runGameTest" to gameTest, "runGameTestVanillaCompat" to vanillaCompat)) {
        val world = file(run.runDir).resolve("world")
        tasks.named(task) { doFirst { delete(world) } }
    }
    tasks.named("runGameTestVanillaCompat") { mustRunAfter("runGameTest") }
    tasks.named("check") { dependsOn("runGameTestVanillaCompat") }
}

dependencies {
    minecraft("com.mojang:minecraft:26.3")
    implementation("net.fabricmc:fabric-loader:0.20.1")
    implementation("net.fabricmc.fabric-api:fabric-api:0.169.0+26.3")

    // the simulation, shipped inside the mod jar (jar-in-jar)
    implementation(project(":core"))
    include(project(":core"))

    // remote access for the web app (/typhon web), and the libraries it needs, also jar-in-jar;
    // Minecraft provides Gson and SLF4J. The native WebRTC library is not shipped: as on Paper, it is
    // fetched when web access is enabled (config/typhon-web.json).
    implementation(project(":remote"))
    include(project(":remote"))
    include("com.google.protobuf:protobuf-java:4.37.0") { isTransitive = false }
    include("tel.schich:libdatachannel-java:0.24.1.1") { isTransitive = false }

    // virtual display entities (packets only) for players without the mod; LGPL-3.0, shipped unmodified
    implementation("eu.pb4:polymer-virtual-entity:0.18.8+26.3")
    include("eu.pb4:polymer-virtual-entity:0.18.8+26.3")
    include("eu.pb4:polymer-common:0.18.8+26.3")

    // optional at run time: only the config screen entrypoint touches it
    "clientCompileOnly"("com.terraformersmc:modmenu:21.0.2") { isTransitive = false }
}

// unit tests of the client's classes that need neither the game nor a GPU (ColumnBlock)
sourceSets.named("test") {
    compileClasspath += sourceSets["client"].output
    runtimeClasspath += sourceSets["client"].output
}

tasks.processResources {
    val version = project.version
    inputs.property("version", version)
    filesMatching("fabric.mod.json") {
        expand("version" to version)
    }
    // the licences of the bundled libraries (libdatachannel-java, protobuf, ...)
    from(rootProject.file("THIRD-PARTY-NOTICES.txt")) { into("META-INF") }
}

// the mod jar carries the third-party notices
val checkNotices by tasks.registering {
    val jar = tasks.jar.flatMap { it.archiveFile }
    inputs.file(jar)
    doLast {
        val file = jar.get().asFile
        val present = ZipFile(file).use { zip -> zip.getEntry("META-INF/THIRD-PARTY-NOTICES.txt") != null }
        if (!present) throw GradleException("META-INF/THIRD-PARTY-NOTICES.txt is missing from " + file.name)
    }
}
tasks.check { dependsOn(checkNotices) }
