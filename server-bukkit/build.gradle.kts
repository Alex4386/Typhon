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
    implementation("com.googlecode.json-simple:json-simple:1.1")
    implementation("org.jetbrains:annotations:21.0.1")
    implementation("io.javalin:javalin:6.6.0")

    // provided by the server or by optional plugins (softdepend)
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
    compileOnly("de.bluecolored:bluemap-api:2.7.6")
    compileOnly("com.sk89q.worldguard:worldguard-bukkit:7.0.13")
    compileOnly("net.coreprotect:coreprotect:22.4")
}

// tests see the provided APIs, as with Maven's provided scope
configurations.testImplementation { extendsFrom(configurations.compileOnly.get()) }

// Web UI (Vite + React), bundled into the jar under /web. Needs node and npm on the PATH.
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

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("plugin.yml") {
        filter { it.replace("\${project.version}", version) }
    }
    from(webBuild) { into("web") }
}

tasks.jar { enabled = false }

tasks.shadowJar {
    archiveBaseName = "typhon"
    archiveClassifier = ""
    // drop unused classes of the libraries, but keep Javalin and Jetty whole (they load classes reflectively)
    minimize {
        exclude(project(":core"))
        exclude(dependency("io.javalin:.*"))
        exclude(dependency("org.eclipse.jetty:.*"))
        exclude(dependency("org.eclipse.jetty.ee10:.*"))
    }
}

tasks.assemble { dependsOn(tasks.shadowJar) }
