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
    maven("https://repo.codemc.io/repository/maven-releases/")
}

val packTool by sourceSets.creating

dependencies {
    compileOnly(project(":allium-api"))
    compileOnly("org.joml:joml:1.10.5")
    compileOnly("org.spigotmc:spigot-api:$spigotApiVersion")
    compileOnly("org.jetbrains:annotations:26.0.2")
    // Optional at runtime: pick block on a crop reads the client's packet through PacketEvents.
    compileOnly("com.github.retrooper:packetevents-api:2.12.1") { isTransitive = false }
    "packToolImplementation"("org.spigotmc:spigot-api:$spigotApiVersion")
    testImplementation(packTool.output)
    testImplementation(project(":allium-api"))
    testImplementation("org.spigotmc:spigot-api:$spigotApiVersion")
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.1")
    testImplementation("org.mockito:mockito-junit-jupiter:5.16.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.1")
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.49.1.0")
    testRuntimeOnly("com.h2database:h2:2.1.214")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(targetJavaVersion)
}
tasks.test { useJUnitPlatform() }

tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("pluginVersion", pluginVersion)
    filesMatching("plugin.yml") { filter { line -> line.replace("\${version}", pluginVersion) } }
}

val packOutput = layout.buildDirectory.file("Crops-resource-pack.zip")
val resourcePack = tasks.register<JavaExec>("resourcePack") {
    group = "build"
    description = "Builds the Crops resource pack"
    dependsOn(tasks.named("packToolClasses"))
    classpath = packTool.runtimeClasspath
    mainClass.set("codes.castled.crops.pack.CropsPackBuilder")
    inputs.dir("pack/assets")
    inputs.file("pack/pack.png")
    inputs.file("src/main/resources/items.yml")
    inputs.file("src/main/resources/crops.yml")
    inputs.file("src/main/resources/kitchen.yml")
    outputs.file(packOutput)
    args(file("pack").absolutePath, file("src/main/resources").absolutePath, packOutput.get().asFile.absolutePath)
}


tasks.jar {
    archiveBaseName.set("Addon-Crops")
    dependsOn(resourcePack)
    from(packOutput) {
        rename { "crops-pack.zip" }
    }
}
