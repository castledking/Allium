plugins {
    java
    id("com.gradleup.shadow")
}

group = rootProject.group
version = rootProject.version
java.toolchain.languageVersion.set(JavaLanguageVersion.of(17))
repositories {
    mavenCentral()
    maven("https://maven.neoforged.net/releases/") { content { includeGroupAndSubgroups("net.neoforged") } }
    maven("https://maven.fabricmc.net/") { content { includeGroup("net.fabricmc") } }
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/") { content { includeGroup("org.spigotmc") } }
    mavenLocal()
}

val spigot = "org.spigotmc:spigot-api:${providers.gradleProperty("spigotApiVersion").get()}"
dependencies {
    compileOnly(project(":"))
    compileOnly(project(":allium-api"))
    compileOnly(project(":allium-core"))
    compileOnly(project(":allium-text"))
    compileOnly(spigot)
    compileOnly("net.fabricmc:fabric-loader:${providers.gradleProperty("fabricLoaderVersion").get()}")
    // Compile against the oldest supported NeoForge loader. Neither mod loader ships in the addon.
    compileOnly("net.neoforged.fancymodloader:language-java:1.0.16") { isTransitive = false }
    compileOnly("net.neoforged.fancymodloader:core:1.0.16") { isTransitive = false }
    compileOnly("net.neoforged:neoforgespi:8.0.0") { isTransitive = false }
    compileOnly("org.apache.maven:maven-artifact:3.8.5") { isTransitive = false }
    implementation("net.dv8tion:JDA:6.8.0") {
        exclude(group = "club.minnced")
        exclude(group = "com.google.crypto.tink")
        exclude(group = "org.slf4j")
    }
    implementation("org.yaml:snakeyaml:2.4")
    compileOnly("org.slf4j:slf4j-api:2.0.16")
    testImplementation("org.slf4j:slf4j-api:2.0.16")
    testImplementation(project(":allium-text"))
    testImplementation(project(":allium-core"))
    testImplementation(project(":allium-api"))
    testImplementation(spigot)
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.1")
    testImplementation("org.mockito:mockito-junit-jupiter:5.16.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.1")
}
tasks.withType<JavaCompile>().configureEach { options.release.set(17) }
tasks.processResources {
    inputs.property("version", project.version)
    filesMatching(listOf("plugin.yml", "fabric.mod.json", "META-INF/mods.toml", "META-INF/neoforge.mods.toml")) { expand("version" to project.version) }
}
tasks.test { useJUnitPlatform(); systemProperty("java.awt.headless", "true") }
tasks.jar { archiveClassifier.set("thin") }
tasks.shadowJar {
    archiveBaseName.set("Addon-Discord")
    archiveClassifier.set("")
    filesMatching("META-INF/services/**") { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    mergeServiceFiles()
    exclude("META-INF/versions/21/**", "META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "**/module-info.class")
    for (pkg in listOf("org.intellij.lang.annotations", "org.jetbrains.annotations", "net.dv8tion", "com.neovisionaries", "okhttp3", "okio", "org.yaml.snakeyaml",
            "com.fasterxml.jackson", "gnu.trove", "org.apache.commons.collections4", "kotlin")) {
        relocate(pkg, "codes.castled.allium.discord.libs.$pkg")
    }
}
tasks.assemble { dependsOn(tasks.shadowJar) }
