import java.security.MessageDigest

// Remote access to a running core: the copy-paste handshake of /typhon web, the WebRTC peer and the
// Connect services the hosted web app calls. Shared by the Paper plugin, the Fabric mod and a standalone
// runner; a host plugs in its thread, its permissions and its command tree (RemoteHost). The core knows
// nothing of it.
plugins {
    `java-library`
    id("com.google.protobuf") version "0.10.1"
}

// as in the core: the hosts provide Gson, and SLF4J (which libdatachannel-java logs to)
val gson = "com.google.code.gson:gson:2.14.0"
val slf4j = "org.slf4j:slf4j-api:2.0.17"
val protobufVersion = "4.37.0"
val libdatachannel = "0.24.1.1"
/** The native jars that Natives fetches, by libdatachannel-java's classifier (Platform.detectArch()). */
val nativeClassifiers = listOf("x86_64", "aarch64", "windows-x86_64", "macos-x86_64", "macos-arm64")

// the API: the .proto files at the root, shared with the web app
sourceSets.main {
    proto.srcDir(rootProject.file("proto"))
}

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:$protobufVersion" }
}

val natives: Configuration by configurations.creating {
    isTransitive = false
}

dependencies {
    implementation(project(":core"))
    // generated messages and the descriptors the Connect dispatcher checks (BSD-3-Clause)
    api("com.google.protobuf:protobuf-java:$protobufVersion")
    // WebRTC data channels: the Java binding only (MPL-2.0, see THIRD-PARTY-NOTICES.txt). The native
    // library is fetched at run time when web is enabled (Natives), not shipped.
    implementation("tel.schich:libdatachannel-java:$libdatachannel") { exclude(group = "org.slf4j") }
    for (c in nativeClassifiers) natives("tel.schich:libdatachannel-java:$libdatachannel:$c")

    compileOnly(gson)
    compileOnly(slf4j)
    testImplementation(gson)
    testImplementation(slf4j)
    testImplementation("it.unimi.dsi:fastutil:8.5.18")
}

// natives.properties: the version and the SHA-256 of each native jar, pinned at build time. Natives
// checks a fetched jar against these, never against what the server it came from says.
val nativeSums = layout.buildDirectory.dir("generated/natives")
val pinNatives by tasks.registering {
    inputs.files(natives)
    outputs.dir(nativeSums)
    val files = natives
    val version = libdatachannel
    val classifiers = nativeClassifiers
    val out = nativeSums
    doLast {
        val lines = mutableListOf("version=$version")
        for (c in classifiers) {
            val jar = files.files.single { it.name == "libdatachannel-java-$version-$c.jar" }
            val sum = MessageDigest.getInstance("SHA-256").digest(jar.readBytes()).joinToString("") { "%02x".format(it) }
            lines += "$c=$sum"
        }
        val file = out.get().file("me/alex4386/typhon/remote/natives.properties").asFile
        file.parentFile.mkdirs()
        file.writeText(lines.joinToString("\n", postfix = "\n"))
    }
}
sourceSets.main { resources.srcDir(pinNatives) }

// the tests load the natives the way a server does, from local copies instead of Maven Central
tasks.test {
    inputs.files(natives)
    val files = natives
    doFirst { systemProperty("typhon.test.natives", files.files.joinToString(File.pathSeparator)) }
}
