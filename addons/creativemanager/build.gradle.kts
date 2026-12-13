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
    maven("https://jitpack.io")
    mavenLocal()
}

dependencies {
    compileOnly(project(":"))
    compileOnly(project(":allium-core"))
    compileOnly(project(":allium-api"))
    compileOnly(project(":allium-legacy"))
    compileOnly(project(":allium-text"))
    compileOnly("org.spigotmc:spigot-api:$spigotApiVersion")
    compileOnly("org.jetbrains:annotations:26.0.2")

    compileOnly("net.luckperms:api:5.4")
    compileOnly("com.github.MilkBowl:VaultAPI:1.7.1")
    compileOnly("net.kyori:adventure-api:4.17.0")
    testImplementation(project(":"))
    testImplementation(project(":allium-core"))
    testImplementation(project(":allium-api"))
    testImplementation(project(":allium-legacy"))
    testImplementation(project(":allium-text"))
    testImplementation("org.spigotmc:spigot-api:$spigotApiVersion")
    testImplementation("org.jetbrains:annotations:26.0.2")
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.1")
    testImplementation("org.mockito:mockito-junit-jupiter:5.16.0")
    testImplementation("org.mockito:mockito-inline:5.2.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.1")
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.49.1.0")
    testImplementation("net.luckperms:api:5.4")
    testImplementation("com.github.MilkBowl:VaultAPI:1.7.1")
    testImplementation("net.kyori:adventure-api:4.17.0")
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
tasks.test {
    useJUnitPlatform()
    jvmArgs("-Xshare:off", "-Dnet.bytebuddy.experimental=true")
}

// A copy beside Allium.jar, in the root build/libs/addons/, so every jar transfers from one place.
val collectJar = tasks.register("collectJar") {
    group = "build"
    description = "Copies the addon jar to the root build/libs/addons/CreativeManager.jar"
    val built = tasks.jar.flatMap { it.archiveFile }
    val collected = rootProject.layout.buildDirectory.file("libs/addons/CreativeManager.jar")
    inputs.file(built)
    outputs.file(collected)
    doLast { built.get().asFile.copyTo(collected.get().asFile, overwrite = true) }
}

tasks.jar {
    archiveBaseName.set("Addon-CreativeManager")
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("libs/addons"))
    finalizedBy(collectJar)
}
