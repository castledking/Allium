plugins { java }

group = rootProject.group
version = rootProject.version

val targetJavaVersion = providers.gradleProperty("targetJavaVersion").get().toInt()
val spigotApiVersion = providers.gradleProperty("spigotApiVersion").get()

java.toolchain.languageVersion.set(JavaLanguageVersion.of(targetJavaVersion))

repositories {
    mavenCentral()
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    maven("https://oss.sonatype.org/content/repositories/snapshots/")
    mavenLocal()
}

// core/ holds the platform-neutral voting service (no Bukkit or Minecraft types). The Fabric and
// NeoForge JARs compile the same sources, so keep it on the JDK and Gson, which every server ships.
sourceSets {
    main {
        java.setSrcDirs(listOf("core/src/main/java", "src/main/java"))
        resources.setSrcDirs(listOf("core/src/main/resources", "src/main/resources"))
    }
    test {
        java.setSrcDirs(listOf("core/src/test/java"))
    }
}

dependencies {
    compileOnly(project(":"))
    compileOnly(project(":allium-core"))
    compileOnly(project(":allium-api"))
    compileOnly(project(":allium-text"))
    compileOnly("org.spigotmc:spigot-api:$spigotApiVersion")
    compileOnly("org.jetbrains:annotations:26.0.2")
    compileOnly("com.google.code.gson:gson:2.10.1")
    testImplementation("com.google.code.gson:gson:2.10.1")
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.1")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(targetJavaVersion)
}
tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("pluginVersion", pluginVersion)
    filesMatching("plugin.yml") { filter { line -> line.replace("\${version}", pluginVersion) } }
}
tasks.test { useJUnitPlatform() }

// A copy beside Allium.jar, in the root build/libs/addons/, so every jar transfers from one place.
val collectJar = tasks.register("collectJar") {
    group = "build"
    description = "Copies the addon jar to the root build/libs/addons/Voting.jar"
    val built = tasks.jar.flatMap { it.archiveFile }
    val collected = rootProject.layout.buildDirectory.file("libs/addons/Voting.jar")
    inputs.file(built)
    outputs.file(collected)
    doLast { built.get().asFile.copyTo(collected.get().asFile, overwrite = true) }
}

tasks.jar {
    archiveBaseName.set("Addon-Voting")
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("libs/addons"))
    finalizedBy(collectJar)
}
