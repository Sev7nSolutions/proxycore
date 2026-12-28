import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

plugins {
    java
    id("com.gradleup.shadow") version "8.3.5"
}

group = "dev.sev7ndev"
version = "1.0.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("com.velocitypowered:velocity-api:3.4.0-SNAPSHOT")
    annotationProcessor("com.velocitypowered:velocity-api:3.4.0-SNAPSHOT")
    implementation("org.yaml:snakeyaml:2.3")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.release.set(21)
}

// Two editions from one codebase: MineVelocity-<version>-EN.jar and -PL.jar.
// Each jar carries only its own language folder and an edition.properties saying which one it is.
val editions = mapOf("en" to "EN", "pl" to "PL")
val editionJars = editions.map { (code, label) ->
    val other = editions.keys.first { it != code }
    val props = tasks.register("edition$label") {
        val out = layout.buildDirectory.dir("edition/$code")
        outputs.dir(out)
        doLast {
            val f = out.get().file("proxycore/edition.properties").asFile
            f.parentFile.mkdirs()
            f.writeText("lang=$code\n")
        }
    }
    tasks.register<ShadowJar>("shadowJar$label") {
        group = "build"
        archiveFileName.set("MineVelocity-${project.version}-$label.jar")
        from(sourceSets.main.get().output) {
            exclude("proxycore/edition.properties")
            exclude("proxycore/lang/$other/**")
        }
        from(props)
        configurations = listOf(project.configurations.runtimeClasspath.get())
        relocate("org.yaml.snakeyaml", "dev.sev7ndev.proxycore.libs.snakeyaml")
    }
}

tasks.shadowJar {
    enabled = false
}

tasks.jar {
    enabled = false
}

tasks.build {
    dependsOn(editionJars)
}
