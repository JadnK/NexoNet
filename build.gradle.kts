plugins {
    alias(libs.plugins.shadow) apply false
    alias(libs.plugins.node) apply false
}

allprojects {
    group = "de.jadenk.nexonet"
    version = rootProject.property("version") as String
}

subprojects {
    plugins.withType<JavaPlugin> {
        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:unchecked"))
        }
        tasks.withType<Jar>().configureEach {
            isPreserveFileTimestamps = false
            isReproducibleFileOrder = true
        }
    }
}

tasks.register<Copy>("dist") {
    group = "distribution"
    description = "Builds NexoNet and copies the runnable jar to build/dist."
    dependsOn(":nexonet-node:shadowJar")
    from(project(":nexonet-node").layout.buildDirectory.dir("libs")) {
        include("NexoNet-*.jar")
    }
    into(layout.buildDirectory.dir("dist"))
}
