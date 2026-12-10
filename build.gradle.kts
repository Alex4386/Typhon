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
    }
}
