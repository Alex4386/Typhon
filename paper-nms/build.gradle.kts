// Paper's server internals (NMS): the one module that compiles against the Paper server rather than
// paper-api. It holds a vendored, trimmed copy of FancySitula (MIT, see FANCYSITULA-LICENSE) under its
// own package, and our classes that use the server internals. The Paper plugin shades it.
// The first setup patches the server jar with Paperclip, whose bzip2 reader the OpenJ9 JIT breaks: run it
// once with OPENJ9_JAVA_OPTIONS='-Xjit:exclude={paperclip/libs/org/apache/commons/compress/compressors/bzip2/*}'
// (the result is cached). HotSpot needs nothing.
plugins {
    `java-library`
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.24"
}

repositories {
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    paperweight.paperDevBundle("26.3.build.273-stable")
    implementation(project(":core"))
}
