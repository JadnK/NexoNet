import com.github.gradle.node.npm.task.NpmTask

plugins {
    base
    alias(libs.plugins.node)
}

val downloadNode = providers.gradleProperty("nexonet.downloadNode").map { it.toBoolean() }.orElse(true)

node {
    download.set(downloadNode)
    version.set("22.12.0")
    npmInstallCommand.set("ci")
}

val buildWeb by tasks.registering(NpmTask::class) {
    group = "build"
    description = "Builds the web panel with Vite."
    dependsOn(tasks.npmInstall)
    args.set(listOf("run", "build"))
    inputs.dir("src")
    inputs.files("index.html", "package.json", "package-lock.json", "vite.config.ts", "tsconfig.json")
    inputs.dir("public")
    outputs.dir(layout.buildDirectory.dir("dist"))
}

val webDist by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
}

artifacts {
    add(webDist.name, layout.buildDirectory.dir("dist")) {
        builtBy(buildWeb)
    }
}

tasks.assemble {
    dependsOn(buildWeb)
}
