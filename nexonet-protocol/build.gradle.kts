plugins {
    `java-library`
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    // Bridge plugins also run on Minecraft 1.20.x servers, which still use Java 17.
    options.release.set(17)
}
