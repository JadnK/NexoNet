plugins {
    java
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    // paper-api declares Java 21 in its metadata; the plugin itself stays Java 17 compatible
    // so it also loads on 1.20.x servers. Only APIs that exist there are used.
    disableAutoTargetJvm()
}

dependencies {
    implementation(project(":nexonet-protocol"))
    compileOnly(libs.paper.api)
    compileOnly(libs.velocity.api)
    compileOnly(libs.bungeecord.api)
    // Only used when LuckPerms is installed on the server; never shipped in the bridge jar.
    compileOnly("net.luckperms:api:5.4")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

tasks.processResources {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filesMatching(listOf("plugin.yml", "bungee.yml", "velocity-plugin.json")) {
        expand(props)
    }
}

tasks.jar {
    archiveFileName.set("nexonet-bridge.jar")
    // The protocol module has no dependencies, so it is simply merged into the plugin jar.
    from(project(":nexonet-protocol").sourceSets.main.get().output)
}
