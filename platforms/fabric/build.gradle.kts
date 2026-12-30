plugins {
    java
    id("net.fabricmc.fabric-loom")
}

val minecraftVersion = providers.gradleProperty("modMinecraftVersion").get()
// The shared versions also feed NeoForge. Only add patch releases exercised on Fabric here.
val supportedVersions = (providers.gradleProperty("modMinecraftVersions").get().split(',') + "26.4.1").distinct()
val loaderVersion = providers.gradleProperty("fabricLoaderVersion").get()
val fabricApiVersion = providers.gradleProperty("fabricApiVersion").get()
val javaVersion = providers.gradleProperty("modJavaVersion").get().toInt()

version = rootProject.version
base.archivesName.set("Allium-Fabric")
java.toolchain.languageVersion.set(JavaLanguageVersion.of(javaVersion))
sourceSets.main {
    java.srcDirs("../../addons/voting/core/src/main/java", "../minecraft/src/main/java", "../portable/src/main/java", "../brigadier/src/main/java",
        "../minecraft-homes/src/main/java", "../minecraft-dialogs/src/main/java", "../../allium-text/src/main/java")
}

loom { serverOnlyMinecraftJar() }

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    implementation("net.fabricmc:fabric-loader:$loaderVersion")
    implementation(fabricApi.module("fabric-command-api-v2", fabricApiVersion))
    implementation(fabricApi.module("fabric-message-api-v1", fabricApiVersion))
    implementation(project(":allium-core"))
    include(project(":allium-core"))
}

tasks.processResources {
    from(rootProject.layout.projectDirectory.dir("addons/voting/core/src/main/resources"))
    val minecraft = supportedVersions.joinToString("\", \"")
    val metadata = mapOf("version" to project.version, "minecraftVersions" to minecraft,
        "loaderVersion" to loaderVersion, "javaVersion" to javaVersion)
    inputs.properties(metadata)
    filesMatching("fabric.mod.json") { expand(metadata) }
    // The icon launchers and mod lists show for Allium.
    from(rootProject.layout.projectDirectory.dir("platforms/icon"))
    // The defaults Allium writes into plugins/Allium on first start (also when this JAR is used on its own).
    from(rootProject.layout.projectDirectory.dir("src/main/resources")) {
        include("config.yml", "modules/*.yml", "lang/*.yml", "info.txt", "rules.txt", "motd.txt", "custom.txt", "broadcasts.txt",
            "itemdb.yml.gz", "kits/starter.yml", "changelogs/*.md")
        into("allium-defaults")
    }
    // Command and usage-line descriptions for /help and usage cards.
    from(rootProject.layout.projectDirectory.file("src/main/resources/command-usages.tsv"))
}

