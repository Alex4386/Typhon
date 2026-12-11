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
    // remote access for the web app (/typhon web): WebRTC and JSON-RPC, shared with the other hosts
    implementation(project(":remote"))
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
// builds. Needs node and npm on the PATH.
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
    inputs.dir("web/src")
    inputs.files("web/index.html", "web/package.json", "web/package-lock.json", "web/vite.config.ts",
        "web/tsconfig.json", "web/components.json")
    outputs.dir("web/dist")
}

// plugin.yml's permissions: generated from the core's command tree, so that they cannot drift from it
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
    filesMatching("plugin.yml") {
        filter { line -> if (line.trim() == "\${permissions}") permissions.readText().trimEnd() else line.replace("\${project.version}", version) }
    }
}

tasks.jar { enabled = false }

tasks.shadowJar {
    archiveBaseName = "typhon"
    archiveClassifier = ""
    // Paper provides SLF4J (libdatachannel-java logs to it)
    dependencies { exclude(dependency("org.slf4j:.*")) }
    // drop unused classes of the libraries, but keep the remote side whole: LSP4J finds its methods by
    // reflection, and libdatachannel's native code calls back into its classes
    minimize {
        exclude(project(":core"))
        exclude(project(":remote"))
        exclude(dependency("org.eclipse.lsp4j:.*"))
        exclude(dependency("tel.schich:.*"))
    }
}

tasks.assemble { dependsOn(tasks.shadowJar) }
tasks.build { dependsOn(webBuild) }
