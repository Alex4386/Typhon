// Remote access to a running core: the temporary link of /typhon web, the WebRTC peer and the JSON-RPC
// methods the hosted web app calls. Shared by the Paper plugin, the Fabric mod and a standalone runner;
// a host plugs in its thread, its permissions and its command tree (RemoteHost). The core knows nothing of it.
plugins {
    `java-library`
}

// as in the core: the hosts provide Gson, and SLF4J (which libdatachannel-java logs to)
val gson = "com.google.code.gson:gson:2.14.0"
val slf4j = "org.slf4j:slf4j-api:2.0.17"

dependencies {
    implementation(project(":core"))
    // JSON-RPC 2.0 (EPL-2.0 OR BSD-3-Clause, used under BSD-3-Clause); its Gson is the host's
    implementation("org.eclipse.lsp4j:org.eclipse.lsp4j.jsonrpc:1.0.0") { exclude(group = "com.google.code.gson") }
    // WebRTC data channels: the binding and the native libdatachannel are MPL-2.0 (see
    // THIRD-PARTY-NOTICES.txt, which the host jars carry). The arch-detect jar holds the natives of
    // Linux x86_64 and aarch64, Windows x86_64 and macOS x86_64 and arm64.
    implementation("tel.schich:libdatachannel-java-arch-detect:0.24.1.1") { exclude(group = "org.slf4j") }

    compileOnly(gson)
    compileOnly(slf4j)
    testImplementation(gson)
    testImplementation(slf4j)
    testImplementation("it.unimi.dsi:fastutil:8.5.18")
}
