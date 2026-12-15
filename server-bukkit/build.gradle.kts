import java.util.zip.ZipFile

// The Paper plugin.
plugins {
    java
    id("com.gradleup.shadow") version "9.2.2"
}

repositories {
    maven("https://maven.enginehub.org/repo/") {
        // POM only: the Gradle metadata of WorldGuard/WorldEdit pins strict Guava/Gson/FastUtil versions
        // that conflict with paper-api
        metadataSources {
            mavenPom()
            ignoreGradleMetadataRedirection()
        }
    }
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.bluecolored.de/releases")
    maven("https://maven.playpro.com")
}

dependencies {
    implementation(project(":core"))
    // remote access for the web app (/typhon web): WebRTC and Connect, shared with the other hosts
    implementation(project(":remote"))
    // the server internals: virtual display entities through the vendored FancySitula
    implementation(project(":paper-nms"))
    implementation("com.googlecode.json-simple:json-simple:1.1")
    implementation("org.jetbrains:annotations:21.0.1")

    // provided by the server or by optional plugins (softdepend)
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    compileOnly("de.bluecolored:bluemap-api:2.7.6")
    compileOnly("com.sk89q.worldguard:worldguard-bukkit:7.0.13")
    compileOnly("net.coreprotect:coreprotect:22.4")
}

// tests see the provided APIs, as with Maven's provided scope
configurations.testImplementation { extendsFrom(configurations.compileOnly.get()) }

// The web app (Vite + React, in web/): hosted on its own, not in the jar; the build checks that it
// builds. Needs node (22.18 or later: the codec test runs a .ts file as it is) and npm on the PATH.
// Windows has npm.cmd only, and a process is not started by a name without its extension there
val npm = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"
val npmInstall by tasks.registering(Exec::class) {
    workingDir = file("web")
    commandLine(npm, "install")
    inputs.files("web/package.json", "web/package-lock.json")
    outputs.dir("web/node_modules")
}
val webBuild by tasks.registering(Exec::class) {
    dependsOn(npmInstall)
    workingDir = file("web")
    commandLine(npm, "run", "build")
    // not src/gen: the build writes it (from the protos, which are an input below)
    inputs.files(fileTree("web/src") { exclude("gen/**") })
    inputs.dir("web/test")
    inputs.dir(rootProject.file("proto")) // the API, generated into web/src/gen by the build
    inputs.dir(rootProject.file("remote/src/test/resources/handshake")) // the fixtures the web test shares
    inputs.files("web/index.html", "web/package.json", "web/package-lock.json", "web/vite.config.ts",
        "web/tsconfig.json", "web/components.json", "web/buf.gen.yaml", rootProject.file("THIRD-PARTY-NOTICES.txt"))
    outputs.dir("web/dist")
}

// paper-plugin.yml's permissions: generated from the core's command tree, so that they cannot drift from it
evaluationDependsOn(":core")
val corePermissions = layout.buildDirectory.file("generated/permissions.yml")
val generatePermissions by tasks.registering(JavaExec::class) {
    val core = project(":core").extensions.getByType<SourceSetContainer>()["main"]
    dependsOn(project(":core").tasks.named("classes"))
    // the test class path: the core with Gson and fastutil, which the hosts provide at run time
    classpath = project(":core").extensions.getByType<SourceSetContainer>()["test"].runtimeClasspath
    mainClass = "me.alex4386.typhon.core.command.PermissionsYaml"
    args(corePermissions.get().asFile.absolutePath)
    inputs.files(core.output)
    outputs.file(corePermissions)
}

tasks.processResources {
    val version = project.version.toString()
    val permissions = corePermissions.get().asFile
    dependsOn(generatePermissions)
    inputs.property("version", version)
    inputs.file(corePermissions)
    filesMatching("paper-plugin.yml") {
        filter { line -> if (line.trim() == "\${permissions}") permissions.readText().trimEnd() else line.replace("\${project.version}", version) }
    }
    // the built-in datapack (products P9): the ash-fog biomes, their tags, the vanilla respirator recipes, the
    // radiant-heat damage type and the block tags (products P29), as the Fabric mod's data generator writes them;
    // Paper discovers it in the bootstrapper (TyphonBootstrap)
    val generated = rootProject.file("fabric/src/main/generated/data/typhon")
    inputs.dir(generated)
    from(generated) {
        include("worldgen/biome/**", "tags/worldgen/biome/**", "recipe/vanilla/**", "damage_type/**", "tags/block/**")
        into("typhon_datapack/data/typhon")
    }
    // vanilla's damage-type tags the radiant-heat type joins (is_fire, bypasses_armor)
    val vanillaDamageTags = rootProject.file("fabric/src/main/generated/data/minecraft/tags/damage_type")
    inputs.dir(vanillaDamageTags)
    from(vanillaDamageTags) { into("typhon_datapack/data/minecraft/tags/damage_type") }
    // the licences of the bundled libraries (libdatachannel-java, protobuf, ...)
    from(rootProject.file("THIRD-PARTY-NOTICES.txt")) { into("META-INF") }
}

tasks.jar { enabled = false }

tasks.shadowJar {
    archiveBaseName = "typhon"
    archiveClassifier = ""
    // Paper provides SLF4J (libdatachannel-java logs to it)
    dependencies { exclude(dependency("org.slf4j:.*")) }
    // another plugin may carry another protobuf
    relocate("com.google.protobuf", "me.alex4386.typhon.libs.protobuf")
    // the vendored FancySitula: FancyHolograms and FancyNpcs carry their own copies
    relocate("de.oliver.fancysitula", "me.alex4386.typhon.libs.fancysitula")
    // drop unused classes of the libraries, but keep the remote side whole: protobuf reaches its
    // classes by reflection, and libdatachannel's native code calls back into its classes
    minimize {
        exclude(project(":core"))
        exclude(project(":remote"))
        exclude(project(":paper-nms"))
        exclude(dependency("com.google.protobuf:.*"))
        exclude(dependency("tel.schich:.*"))
    }
}

tasks.assemble { dependsOn(tasks.shadowJar) }

// the jar carries the third-party notices
val checkNotices by tasks.registering {
    val jar = tasks.shadowJar.flatMap { it.archiveFile }
    inputs.file(jar)
    doLast {
        val file = jar.get().asFile
        val present = ZipFile(file).use { zip -> zip.getEntry("META-INF/THIRD-PARTY-NOTICES.txt") != null }
        if (!present) throw GradleException("META-INF/THIRD-PARTY-NOTICES.txt is missing from " + file.name)
    }
}
tasks.check { dependsOn(checkNotices) }
tasks.build { dependsOn(webBuild) }
