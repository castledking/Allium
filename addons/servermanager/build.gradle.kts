plugins {
    java
    kotlin("jvm") version "2.3.10"
    id("com.gradleup.shadow")
}

group = rootProject.group
version = rootProject.version

val targetJavaVersion = providers.gradleProperty("targetJavaVersion").get().toInt()
val spigotApiVersion = providers.gradleProperty("spigotApiVersion").get()
java.toolchain.languageVersion.set(JavaLanguageVersion.of(targetJavaVersion))

repositories {
    mavenCentral()
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    mavenLocal()
}

dependencies {
    implementation("org.json:json:20240303")
    implementation("com.github.junrar:junrar:7.5.6")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("net.kyori:adventure-text-serializer-legacy:4.21.0")
    implementation("net.kyori:adventure-text-serializer-gson:4.21.0")
    implementation("net.kyori:adventure-text-serializer-plain:4.21.0")
    compileOnly(project(":allium-api"))
    compileOnly("org.spigotmc:spigot-api:$spigotApiVersion")
    compileOnly("com.google.code.gson:gson:2.10.1")
    compileOnly("org.jetbrains:annotations:26.0.2")
    testImplementation(project(":allium-api"))
    testImplementation("org.spigotmc:spigot-api:$spigotApiVersion")
    testImplementation("com.google.code.gson:gson:2.10.1")
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.1")
    testImplementation("org.mockito:mockito-junit-jupiter:5.16.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.1")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(targetJavaVersion)
}
tasks.test {
    useJUnitPlatform()
    jvmArgs("-Xshare:off", "-Dnet.bytebuddy.experimental=true")
}
tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("pluginVersion", pluginVersion)
    filesMatching("plugin.yml") { expand("version" to pluginVersion) }
}
tasks.jar { archiveClassifier.set("thin") }
tasks.shadowJar {
    archiveBaseName.set("Addon-ServerManager")
    archiveClassifier.set("")
    filesMatching(listOf("META-INF/services/**", "META-INF/*.kotlin_module")) { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**/module-info.class", "module-info.class")
    // Keep dependencies private even when another plugin provides a different version.
    for (pkg in listOf("kotlin", "org.json", "net.kyori", "org.apache.commons", "com.github.junrar", "org.tukaani")) {
        relocate(pkg, "codes.castled.servermanager.internal.$pkg")
    }
    dependencies {
        // Junrar should log through the SLF4J provider bundled with the server.
        exclude(dependency("org.slf4j:slf4j-api:.*"))
        exclude(dependency("com.google.code.gson:gson:.*"))
        exclude(dependency("org.jetbrains:annotations:.*"))
    }
}
tasks.assemble { dependsOn(tasks.shadowJar) }
