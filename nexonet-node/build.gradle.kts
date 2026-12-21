plugins {
    application
    alias(libs.plugins.shadow)
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

val bridge by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val web by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val skipWeb = providers.gradleProperty("nexonet.skipWeb").map { it.toBoolean() }.orElse(false)

dependencies {
    implementation(project(":nexonet-protocol"))
    implementation(libs.javalin)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.jsr310)
    implementation(libs.sqlite)
    implementation(libs.bcrypt)
    implementation(libs.oshi)
    implementation(libs.snakeyaml)
    implementation(libs.mariadb)
    implementation(libs.postgresql)
    implementation(libs.angus.mail)
    implementation(libs.slf4j)
    implementation(libs.logback)

    bridge(project(path = ":nexonet-bridge", configuration = "runtimeElements"))
    if (!skipWeb.get()) {
        web(project(path = ":nexonet-web", configuration = "webDist"))
    }

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

application {
    mainClass.set("de.jadenk.nexonet.node.NexoNet")
}

val embeddedResources = layout.buildDirectory.dir("generated/embedded")

val collectEmbedded by tasks.registering(Sync::class) {
    from(bridge) {
        include("nexonet-bridge.jar")
        into("bridge")
    }
    from(web) {
        into("web")
    }
    into(embeddedResources)
}

sourceSets.main {
    resources.srcDir(collectEmbedded)
}

tasks.processResources {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filesMatching("nexonet-version.properties") {
        expand(props)
    }
}

tasks.shadowJar {
    archiveBaseName.set("NexoNet")
    archiveClassifier.set("")
    archiveVersion.set(project.version.toString())
    mergeServiceFiles()
    manifest {
        attributes(
            "Main-Class" to "de.jadenk.nexonet.node.NexoNet",
            "Implementation-Title" to "NexoNet",
            "Implementation-Version" to project.version,
            "Multi-Release" to "true",
        )
    }
}

tasks.jar {
    archiveClassifier.set("plain")
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}

tasks.test {
    useJUnitPlatform()
}
