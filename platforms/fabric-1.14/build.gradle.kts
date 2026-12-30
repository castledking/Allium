plugins {
    java
    id("net.fabricmc.fabric-loom-remap")
}

version = rootProject.version
base.archivesName.set("Allium-Fabric-1.14")
java.toolchain.languageVersion.set(JavaLanguageVersion.of(17))
sourceSets.main {
    java.srcDirs("../portable/src/main/java", "../brigadier/src/main/java", "../../allium-text/src/main/java")
    // Kits and give commands read Paper's item specs from allium-core, which this Java 8 adapter does not carry.
    java.exclude("**/NativeKitCommands.java", "**/NativeGive*.java", "**/NativeXpBottleCommands.java", "**/NativeChequeCommands.java", "**/NativePowerTool*.java")
}
loom { serverOnlyMinecraftJar() }

val commandsApi = "net.fabricmc.fabric-api:fabric-commands-v0:0.1.1+591e97ae42"
val apiBase = "net.fabricmc.fabric-api:fabric-api-base:0.1.0+2983bc0442"
// Server ticks, from the same Fabric API release as the commands module: joins, quits and the MOTD on join.
val lifecycleApi = "net.fabricmc.fabric-api:fabric-events-lifecycle-v0:0.1.1+591e97ae42"

dependencies {
    minecraft("com.mojang:minecraft:1.14")
    // This early Yarn release's v1 artifact has the original, correctly ordered namespaces.
    mappings("net.fabricmc:yarn:1.14+build.21")
    modImplementation("net.fabricmc:fabric-loader:0.16.14")
    modImplementation(commandsApi)
    modImplementation(lifecycleApi)
    modImplementation(apiBase)
    // Minecraft 1.14's Fabric API modules were distributed separately. Keep this install one JAR.
    include(commandsApi)
    include(lifecycleApi)
    include(apiBase)
}

tasks.withType<JavaCompile>().configureEach { options.release.set(8) }

tasks.processResources {
    inputs.property("version", project.version)
    filesMatching("fabric.mod.json") { expand("version" to project.version) }
    // The icon launchers and mod lists show for Allium.
    from(rootProject.layout.projectDirectory.dir("platforms/icon"))
    // The defaults Allium writes into plugins/Allium on first start (also when this JAR is used on its own).
    from(rootProject.layout.projectDirectory.dir("src/main/resources")) {
        include("config.yml", "modules/*.yml", "lang/*.yml", "info.txt", "rules.txt", "motd.txt", "custom.txt", "broadcasts.txt", "changelogs/*.md")
        into("allium-defaults")
    }
    // Command and usage-line descriptions for /help and usage cards.
    from(rootProject.layout.projectDirectory.file("src/main/resources/command-usages.tsv"))
}

tasks.register<Copy>("stagePlatformJar") {
    from(tasks.remapJar.flatMap { it.archiveFile })
    into(rootProject.layout.buildDirectory.dir("platforms/adapters/fabric"))
}
