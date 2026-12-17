plugins {
    `java-library`
    `maven-publish`
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    withSourcesJar()
    withJavadocJar()
}

dependencies {
    // Paper, Velocity and BungeeCord ship Gson, so plugins do not have to shade it.
    api(libs.gson)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    // Usable from plugins on Minecraft 1.20.x servers, which still run Java 17.
    options.release.set(17)
}

tasks.withType<Javadoc>().configureEach {
    (options as StandardJavadocDocletOptions).apply {
        encoding = "UTF-8"
        addStringOption("Xdoclint:none", "-quiet")
    }
}

tasks.test {
    useJUnitPlatform()
}

publishing {
    publications {
        create<MavenPublication>("api") {
            // JitPack serves the module as com.github.JadnK.NexoNet:nexonet-api:<tag>.
            if (System.getenv("JITPACK") == "true") {
                groupId = "com.github.JadnK.NexoNet"
            }
            artifactId = "nexonet-api"
            from(components["java"])
            pom {
                name.set("NexoNet API")
                description.set("Java client for the NexoNet HTTP API: start, stop and query Minecraft servers from plugins.")
                url.set("https://github.com/JadnK/NexoNet")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
            }
        }
    }
}
