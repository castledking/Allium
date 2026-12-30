import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.attributes.java.TargetJvmVersion
import org.gradle.jvm.tasks.Jar
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

group = property("group") as String
version = property("version") as String

// Shipped classes keep source file names and line numbers, so stack traces stay readable, but drop
// local variable tables: about 7% of Allium's bytecode. Tests, and the public API JAR that addon
// authors read in their IDE, keep full debug information.
allprojects {
    tasks.withType<JavaCompile>().configureEach {
        if (project.path != ":allium-api" && !name.contains("Test", ignoreCase = true)) {
            options.debugOptions.debugLevel = "source,lines"
        }
    }
}

val spigotApiVersion = providers.gradleProperty("spigotApiVersion").get()
val targetJavaVersion = providers.gradleProperty("targetJavaVersion").get().toInt()
val coreProject = project(":allium-core")
evaluationDependsOn(":allium-core")
val apiProject = project(":allium-api")
evaluationDependsOn(":allium-api")
val alliumApiVersion = providers.gradleProperty("alliumApiVersion").get()

repositories {
    mavenLocal()
    mavenCentral()
    maven("https://repo.faststats.dev/releases/")
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://oss.sonatype.org/content/repositories/snapshots/")
    maven("https://repo.extendedclip.com/releases/")
    maven("https://repo.codemc.io/repository/maven-releases/")
    maven("https://nexus.scarsz.me/content/groups/public/")
    maven("https://jitpack.io")
    maven("https://repo.nexomc.com/releases")
    maven("https://repo.oraxen.com/releases")
    maven("https://repo.momirealms.net/releases/")
    maven("https://repo.nightexpressdev.com/releases")
    maven("https://libraries.minecraft.net")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(targetJavaVersion))
    }
}

// Provider APIs remain compile-only and never enter shared/main signatures.
val providerSources = listOf("nexoAdapter", "craftengineAdapter", "oraxenAdapter", "nightcoreAdapter")
val providerJavaCompiler = javaToolchains.compilerFor {
    languageVersion.set(JavaLanguageVersion.of(21))
}
val providerTestLauncher = javaToolchains.launcherFor {
    languageVersion.set(JavaLanguageVersion.of(21))
}
providerSources.forEach { name ->
    sourceSets.create(name) {
        compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
    }
    configurations.named(sourceSets[name].compileClasspathConfigurationName) {
        attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21)
    }
}

// Optional protection hooks: compiled against public plugin APIs, Java 17 bytecode, loaded reflectively.
val hookSources = listOf("griefpreventionHook")
hookSources.forEach { name ->
    sourceSets.create(name) {
        compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
    }
}

// Paper-only code compiled against paper-api and loaded reflectively, so Spigot never loads it:
// Brigadier command registration (Paper 1.20.6+) and dialogs (Paper 1.21.7+).
val paperSources = listOf("paperCommands", "paperDialogs")
paperSources.forEach { name ->
    sourceSets.create(name) {
        compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
    }
    configurations.named(sourceSets[name].compileClasspathConfigurationName) {
        attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21)
    }
}

// The shared Brigadier layer of the Fabric and NeoForge adapters (commands, /help, usage cards,
// hide.yml), compiled here so tests can drive it with a real dispatcher and no game.
val nativeBrigadier by sourceSets.creating {
    java.srcDir("platforms/brigadier/src/main/java")
    compileClasspath += sourceSets.main.get().compileClasspath
}

sourceSets.test {
    compileClasspath += nativeBrigadier.output
    runtimeClasspath += nativeBrigadier.output
    hookSources.forEach { name ->
        compileClasspath += sourceSets[name].output
        runtimeClasspath += sourceSets[name].output
    }
    providerSources.forEach { name ->
        compileClasspath += sourceSets[name].output
        runtimeClasspath += sourceSets[name].output
    }
}
configurations.testCompileClasspath {
    attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21)
}
configurations.testRuntimeClasspath {
    attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 21)
}

// FastStats core/config, shaded unrelocated into the Paper jar below. Gson is provided by the
// server and excluded here; the shaded core only uses stable JsonObject APIs.
val faststatsRuntime by configurations.creating {
    isCanBeConsumed = false
    exclude(group = "com.google.code.gson")
    exclude(group = "org.jspecify")
}

sourceSets.main {
    compileClasspath += faststatsRuntime
}

dependencies {
    implementation(coreProject)
    implementation(apiProject)
    implementation(project(":allium-legacy"))
    "nativeBrigadierCompileOnly"("com.mojang:brigadier:1.0.18")
    testImplementation("com.mojang:brigadier:1.0.18")

    add("nexoAdapterCompileOnly", "com.nexomc:nexo:1.29.1") { isTransitive = false }
    add("craftengineAdapterCompileOnly", "net.momirealms:craft-engine-core:26.9.1") { isTransitive = false }
    add("craftengineAdapterCompileOnly", "net.momirealms:craft-engine-bukkit:26.9.1") { isTransitive = false }
    add("oraxenAdapterCompileOnly", "io.th0rgal:oraxen:1.211.0") { isTransitive = false }
    add("nightcoreAdapterCompileOnly", "su.nightexpress.nightcore:main:2.16.6") { isTransitive = false }
    add("nightcoreAdapterCompileOnly", "su.nightexpress.nightcore:bridge:2.16.6") { isTransitive = false }
    add("nightcoreAdapterCompileOnly", "su.nightexpress.nightcore:utils:2.16.6") { isTransitive = false }
    add("griefpreventionHookCompileOnly", "com.github.GriefPrevention:GriefPrevention:16.18.2") { isTransitive = false }
    add("paperCommandsCompileOnly", "io.papermc.paper:paper-api:1.21.8-R0.1-SNAPSHOT")
    add("paperDialogsCompileOnly", "io.papermc.paper:paper-api:1.21.8-R0.1-SNAPSHOT")

    // Shared baseline server API: Spigot 1.20
    compileOnly("org.spigotmc:spigot-api:$spigotApiVersion")

    // Provided optional runtime APIs (Paper Adventure is provided by Paper at runtime; isolated behind AdventureTextBridge)
    compileOnly("net.kyori:adventure-api:4.17.0")
    compileOnly("org.jetbrains:annotations:26.0.2")
    compileOnly("com.github.MilkBowl:VaultAPI:1.7.1")
    // /creativemanager reads and writes flags through LuckPerms when it is installed (never shaded).
    compileOnly("net.luckperms:api:5.4")
    compileOnly("me.clip:placeholderapi:2.11.6")
    compileOnly("net.kyori:adventure-text-serializer-plain:4.17.0")
    // Paper supplies it: reads Allium's rendered line back for signed chat (ChatService.PaperSigned).
    compileOnly("net.kyori:adventure-text-serializer-json:4.17.0")
    compileOnly("com.discordsrv:discordsrv:1.30.3") { isTransitive = false }
    compileOnly("com.github.retrooper:packetevents-api:2.12.1") { isTransitive = false }

    // Shaded runtime dependencies (audited for Java 17 bytecode compatibility)
    implementation("com.zaxxer:HikariCP:5.1.0")
    add("faststatsRuntime", "dev.faststats.metrics:core:0.33.0")
    add("faststatsRuntime", "dev.faststats.metrics:config:0.33.0")
    compileOnly("com.google.code.gson:gson:2.11.0")

    // Testing
    testImplementation("org.spigotmc:spigot-api:$spigotApiVersion")
    testImplementation("dev.faststats.metrics:core:0.33.0") {
        exclude(group = "com.google.code.gson")
        exclude(group = "org.jspecify")
    }
    testImplementation("dev.faststats.metrics:config:0.33.0") {
        exclude(group = "com.google.code.gson")
        exclude(group = "org.jspecify")
    }
    testImplementation("com.nexomc:nexo:1.29.1") { isTransitive = false }
    testImplementation("net.momirealms:craft-engine-core:26.9.1") { isTransitive = false }
    testImplementation("net.momirealms:craft-engine-bukkit:26.9.1") { isTransitive = false }
    testImplementation("io.th0rgal:oraxen:1.211.0") { isTransitive = false }
    testImplementation("com.github.GriefPrevention:GriefPrevention:16.18.2") { isTransitive = false }
    testRuntimeOnly("org.jetbrains.kotlin:kotlin-stdlib:2.1.20")
    testImplementation("net.kyori:adventure-api:4.17.0")
    testImplementation("net.kyori:adventure-text-serializer-legacy:4.17.0")
    testImplementation("net.kyori:adventure-text-serializer-gson:4.17.0")
    testImplementation("com.github.MilkBowl:VaultAPI:1.7.1")
    testImplementation("net.luckperms:api:5.4")
    testImplementation("com.discordsrv:discordsrv:1.30.3") { isTransitive = false }
    testImplementation("com.github.retrooper:packetevents-api:2.12.1") { isTransitive = false }
    testImplementation("com.github.retrooper:packetevents-netty-common:2.12.1") { isTransitive = false }
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.1")
    testImplementation("org.mockito:mockito-junit-jupiter:5.16.0")
    testImplementation("org.mockito:mockito-inline:5.2.0")
    testImplementation("org.jetbrains:annotations:26.0.2")
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.49.1.0")
}

// One core pack per jar. The public build uses the checked-in art. A local SF build can
// substitute the archived textures and exact Spawner Changer model without committing them.
val distributablePack = providers.gradleProperty("distributablePack").map { it.equals("true", ignoreCase = true) }.getOrElse(false)
val sfArchive = if (distributablePack) null else listOfNotNull(
    providers.gradleProperty("sfPlugins").orNull?.let(::File),
    File("/mnt/storage/LegacySFResources"),
    System.getenv("SF")?.takeIf { it.isNotBlank() }?.let(::File)
).firstOrNull { File(it, "Nexo/pack/assets/sf/textures/items/tree_axe.png").isFile }
val corePackDir = layout.buildDirectory.dir("pack")
val corePack = tasks.register<JavaExec>("corePack") {
    group = "build"
    description = "Builds the hide hint, Invsee icons, and legacy tool resource pack."
    classpath = coreProject.the<SourceSetContainer>()["main"].runtimeClasspath
    mainClass.set("codes.castled.allium.pack.CorePackMain")
    inputs.file("pack/manifest.json")
    inputs.dir("pack/assets")
    inputs.property("sfArchive", sfArchive?.absolutePath.orEmpty())
    outputs.dir(corePackDir)
    doFirst { delete(corePackDir) }
    args("build", file("pack/manifest.json").absolutePath, file("pack").absolutePath, corePackDir.get().asFile.absolutePath)
    sfArchive?.let {
        val assets = it.resolve("Nexo/pack/assets/sf")
        inputs.dir(assets.resolve("textures/items"))
        inputs.file(assets.resolve("models/items/spawner_changer.json"))
        args("--sf-archive", it.absolutePath)
    }
}

// The addon API jar: allium-api plus the allium-core types its signatures use (command specs and the
// scheduler interfaces). Addons compile against it with compileOnly; Allium.jar provides it at runtime.
val apiJar = tasks.register<Jar>("apiJar") {
    group = "build"
    description = "Builds the Allium addon API jar (compileOnly for addons; never shade it)."
    archiveFileName.set("Allium-API-$alliumApiVersion.jar")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    from(apiProject.the<SourceSetContainer>()["main"].output)
    from(coreProject.the<SourceSetContainer>()["main"].output) {
        include("codes/castled/allium/command/spec/**")
        exclude("codes/castled/allium/command/spec/CoreCommandSpecs*", "codes/castled/allium/command/spec/CommandFamilyPolicy*")
        include("codes/castled/allium/scheduler/TaskScheduler*.class", "codes/castled/allium/scheduler/TaskHandle*.class")
    }
    manifest {
        attributes("Allium-API-Version" to alliumApiVersion)
    }
}

tasks {
    withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(targetJavaVersion)
    }

    // Pinned provider APIs use Java 21; adapters still emit Java 17 bytecode.
    (providerSources + paperSources).forEach { name ->
        named<JavaCompile>(sourceSets[name].compileJavaTaskName) {
            javaCompiler.set(providerJavaCompiler)
        }
    }
    named<JavaCompile>("compileTestJava") {
        javaCompiler.set(providerJavaCompiler)
    }

    processResources {
        // Only the compressed item database is shipped.
        exclude("itemdb.yml")
        // A plain token replace, not expand(): Groovy templates cap literal text at 65535 characters,
        // which plugin.yml has outgrown.
        val pluginVersion = project.version.toString()
        inputs.property("pluginVersion", pluginVersion)
        filesMatching("plugin.yml") {
            filter { line -> line.replace("\${version}", pluginVersion) }
        }
        // The deterministic core pack and its manifest ship inside the plugin jar.
        from(corePack) { into("pack") }
        from("pack/manifest.json") { into("pack") }
        // FastStats token, injected at build time so forks don't report to Allium's project:
        // FASTSTATS_TOKEN env (CI secret), -Pfaststats.token, or the git-ignored faststats.token file.
        val faststatsToken = providers.environmentVariable("FASTSTATS_TOKEN")
            .orElse(providers.gradleProperty("faststats.token"))
            .orElse(providers.fileContents(layout.projectDirectory.file("faststats.token")).asText.map { it.trim() })
            .orElse("")
        inputs.property("faststatsToken", faststatsToken)
        doLast {
            val tokenFile = destinationDir.resolve("META-INF/faststats/Allium.token")
            tokenFile.parentFile.mkdirs()
            tokenFile.writeText(faststatsToken.get())
        }
    }

    val addonChecksumOutput = layout.buildDirectory.file("generated/addon-checksums/addon-checksums.txt")
    val officialAddonProjects = listOf(
        ":addons:crops",
        ":addons:creativemanager",
        ":addons:curios",
        ":addons:importer",
        ":addons:menus",
        ":addons:ores",
        ":addons:partylocator",
        ":addons:servermanager",
        ":addons:spawnercraft",
        ":addons:voting",
        ":addons:discord"
    )
    officialAddonProjects.forEach { evaluationDependsOn(it) }
    val addonChecksums by registering {
        group = "build"
        description = "Generates SHA-256 checksums for official addon jars embedded in Allium.jar"
        val jarTasks = officialAddonProjects.map { project(it).tasks.named<Jar>(if (it == ":addons:servermanager" || it == ":addons:discord") "shadowJar" else "jar") }
        dependsOn(jarTasks)
        val jarFiles = jarTasks.map { it.flatMap { jarTask -> jarTask.archiveFile } }
        inputs.files(jarFiles)
        outputs.file(addonChecksumOutput)
        doLast {
            val outFile = addonChecksumOutput.get().asFile
            outFile.parentFile.mkdirs()
            val lines = jarFiles.map { it.get().asFile }.sortedBy { it.name }.map { jar ->
                val md = MessageDigest.getInstance("SHA-256")
                jar.inputStream().use { input ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                    }
                }
                val hex = HexFormat.of().formatHex(md.digest())
                "$hex  ${jar.name}"
            }
            outFile.writeText(lines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        }
    }

    shadowJar {
        archiveBaseName.set("Allium")
        archiveClassifier.set("")
        archiveVersion.set("")
        dependsOn(addonChecksums)
        from(addonChecksumOutput) {
            into("META-INF/allium")
        }
        providerSources.forEach { from(sourceSets[it].output) }
        hookSources.forEach { from(sourceSets[it].output) }
        paperSources.forEach { from(sourceSets[it].output) }
        from({ faststatsRuntime.map(::zipTree) }) {
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            exclude("module-info.class")
            exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
        }

        // Preserve HikariCP internals and all allium-core / allium-api / allium-legacy bootstrap classes
        minimize {
            exclude(project(":allium-core"))
            exclude(project(":allium-api"))
            exclude(project(":allium-legacy"))
            exclude(project(":allium-text"))
            exclude(dependency("com.zaxxer:HikariCP:.*"))
            exclude(dependency("org.bstats:.*:.*"))
            exclude(dependency("dev.faststats.metrics:.*:.*"))
        }

        exclude("META-INF/maven/**", "org/jetbrains/annotations/**", "org/intellij/lang/**")

        // The 1.12.2-1.19.4 compatibility runtime ships in Allium-Legacy-<version>.jar. The runtime
        // here uses two of the shared Java 8 helpers; the bootstrap names the right JAR on old servers.
        exclude("codes/castled/allium/legacy/**")
        val modernPortable = listOf("SpectateCommands", "PlayerNameSearch", "DiagnosticSearch", "SilentActions", "CustomTextFolder", "ConfigLayout", "LegacyEnchantments", "SignClipboard", "VanishLevels", "update/")
        exclude { element ->
            val path = element.path
            path.startsWith("codes/castled/allium/portable/") && path.endsWith(".class")
                    && modernPortable.none { path.startsWith("codes/castled/allium/portable/$it") }
        }

        mergeServiceFiles()

        relocate("com.zaxxer.hikari", "codes.castled.allium.lib.hikari")
        relocate("org.bstats", "codes.castled.allium.lib.bstats")

        // Classes left out (the compatibility runtime, addon code) must not be referenced by
        // anything shipped: every Allium class named in a shipped class has to be in the JAR too.
        doLast {
            ZipFile(archiveFile.get().asFile).use { zip ->
                val classes = zip.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.toList()
                val shipped = classes.toSet()
                val reference = Regex("codes/castled/allium/[A-Za-z0-9_$/]+")
                val missing = sortedSetOf<String>()
                for (name in classes) {
                    val text = zip.getInputStream(zip.getEntry(name)).use { String(it.readBytes(), Charsets.ISO_8859_1) }
                    for (match in reference.findAll(text)) {
                        if ("${match.value}.class" !in shipped && match.value.substringAfterLast('/')[0].isUpperCase()) {
                            missing.add("$name -> ${match.value}")
                        }
                    }
                }
                check(missing.isEmpty()) { "Allium-Paper refers to classes it does not ship: ${missing.take(10)}" }
            }
        }
    }

    build {
        dependsOn(shadowJar, apiJar)
    }

    test {
        javaLauncher.set(providerTestLauncher)
        useJUnitPlatform()
        jvmArgs("-Xshare:off", "-Dnet.bytebuddy.experimental=true")
        // Mockito keeps every call made on a live mock, and some tests leave mocks in static fields, so
        // the suite outgrew Gradle's default 512 MB test heap.
        maxHeapSize = "1g"
        testLogging {
            exceptionFormat = TestExceptionFormat.FULL
        }
    }
}

// Allium-Legacy-<version>.jar: the shared Java 8 bootstrap, the 1.12.2-1.19.4 compatibility runtime
// and the defaults it reads. Nothing in it needs Java 17, so Java 8 servers can load all of it.
evaluationDependsOn(":allium-legacy")
val legacyRuntimeProject = project(":allium-legacy")
// bStats for the Legacy JAR, relocated as in the Paper one.
val legacyBstats by configurations.creating { isTransitive = false }
dependencies { legacyBstats("org.bstats:bstats-bukkit:3.2.1"); legacyBstats("org.bstats:bstats-base:3.2.1") }
val legacyPlatformJar by tasks.registering(com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar::class) {
    group = "build"
    description = "Builds the Minecraft 1.12.2-1.19.4 artifact (Allium-Legacy-<version>.jar)."
    archiveFileName.set("Allium-Legacy-${project.version}.jar")
    destinationDirectory.set(layout.buildDirectory.dir("platforms/legacy"))
    from(legacyRuntimeProject.extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":allium-text").extensions.getByType<SourceSetContainer>()["main"].output)
    configurations.set(setOf(legacyBstats))
    relocate("org.bstats", "codes.castled.allium.lib.bstats")
    from(tasks.named("processResources")) {
        include(
            "plugin.yml", "config.yml", "modules/*.yml", "lang/*.yml", "command-usages.tsv",
            "startups.txt", "info.txt", "rules.txt", "motd.txt", "custom.txt",
            "broadcasts.txt", "kits/**", "tools/**", "changelogs/*.md"
        )
    }
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    duplicatesStrategy = DuplicatesStrategy.FAIL
    // Java 8 servers must be able to load every class, so refuse anything newer than class version 52.
    doLast {
        ZipFile(archiveFile.get().asFile).use { zip ->
            val newer = zip.entries().asSequence().filter { it.name.endsWith(".class") }.mapNotNull { entry ->
                val header = zip.getInputStream(entry).use { it.readNBytes(8) }
                val major = ((header[6].toInt() and 0xFF) shl 8) or (header[7].toInt() and 0xFF)
                if (major > 52) "${entry.name} (class version $major)" else null
            }.toList()
            check(newer.isEmpty()) { "Allium-Legacy must be Java 8 bytecode: ${newer.take(5)}" }
        }
    }
}

val paperPlatformJar by tasks.registering(Copy::class) {
    group = "build"
    description = "Stages the versioned Paper artifact (also used on Spigot, Purpur and Folia)."
    val paperJar = tasks.named<Jar>("shadowJar")
    from(paperJar.flatMap { it.archiveFile })
    into(layout.buildDirectory.dir("platforms/paper"))
    rename { "Allium-Paper-${project.version}.jar" }
}

// The platform and addon jars are produced into private directories (above, and each
// addon's own build/libs) and copied from there by these two tasks. Sharing one
// destination directory between the producing tasks themselves lets a re-run of one
// (Gradle cleans stale outputs from a task's output directory) delete the jars the
// others produced; a single owning Copy per shared directory avoids that.
val platformJars by tasks.registering(Copy::class) {
    group = "build"
    description = "Stages the versioned platform artifacts in build/libs/platforms/."
    into(layout.buildDirectory.dir("libs/platforms"))
    from(layout.buildDirectory.file("platforms/paper/Allium-Paper-${project.version}.jar"))
    from(layout.buildDirectory.file("platforms/legacy/Allium-Legacy-${project.version}.jar"))
    dependsOn(paperPlatformJar, legacyPlatformJar)
}

val collectAddonJars by tasks.registering(Copy::class) {
    group = "build"
    description = "Copies the versioned addon jars to build/libs/addons/."
    val addonProjects = listOf(
        ":addons:crops", ":addons:creativemanager", ":addons:curios", ":addons:importer",
        ":addons:menus", ":addons:ores", ":addons:partylocator", ":addons:servermanager",
        ":addons:spawnercraft", ":addons:voting", ":addons:discord"
    )
    from(addonProjects.map { project(it).tasks.named<Jar>(if (it == ":addons:servermanager" || it == ":addons:discord") "shadowJar" else "jar").flatMap { task -> task.archiveFile } })
    into(layout.buildDirectory.dir("libs/addons"))
}

tasks.named("build") { dependsOn(platformJars, collectAddonJars) }

if (findProject(":allium-fabric") != null) {
    // Allium-Universal-<version>.jar: the four platform artifacts in one file. Each loader reads
    // only its own metadata (plugin.yml, fabric.mod.json, META-INF/neoforge.mods.toml) and
    // entry point, and the Bukkit bootstrap already picks the modern or legacy runtime by
    // server version, so the jars only have to share one class space. Where two jars carry
    // the same entry the first copy below wins: Legacy first, so shared classes are the
    // Java 8 bytecode every platform's JVM can load; Fabric next for the same reason (its
    // shared brigadier/portable classes are Java 8, which Fabric 1.14's JVM needs), except
    // its minecraft and voting packages, which are Java 25 bytecode only a Fabric 26.x
    // server could load — NeoForge's Java 17 copies of those loader-agnostic packages win
    // instead; Paper last.
    // Standalone Fabric needs the nested core. Universal already ships its classes at
    // the root from NeoForge/Paper, so remove both the second copy and its loader entry.
    val fabricArtifact = layout.buildDirectory.file("platforms/fabric/Allium-Fabric-${project.version}.jar")
    val nestedCore = "META-INF/jars/allium-core-${project.version}.jar"
    val universalMetadata = layout.buildDirectory.file("generated/universal/fabric.mod.json")
    val universalFabricMetadata by tasks.registering {
        dependsOn(":allium-fabric-universal:stagePlatformJar")
        inputs.file(fabricArtifact)
        inputs.property("nestedCore", nestedCore)
        outputs.file(universalMetadata)
        doLast {
            val metadata = ZipFile(fabricArtifact.get().asFile).use { zip ->
                zip.getInputStream(zip.getEntry("fabric.mod.json")).reader().use {
                    JsonSlurper().parse(it) as Map<*, *>
                }
            }
            val jars = (metadata["jars"] as List<*>).filterNot { (it as Map<*, *>)["file"] == nestedCore }
            val output = universalMetadata.get().asFile
            output.parentFile.mkdirs()
            output.writeText(JsonOutput.toJson(metadata + ("jars" to jars)))
        }
    }
    val sharedCoreJar = coreProject.tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val universalPlatformJar by tasks.registering(Jar::class) {
        inputs.file(sharedCoreJar)
        group = "build"
        description = "Builds Allium-Universal-<version>.jar: Paper, Legacy, Fabric and NeoForge in one jar."
        archiveFileName.set("Allium-Universal-${project.version}.jar")
        destinationDirectory.set(layout.buildDirectory.dir("libs"))
        dependsOn(paperPlatformJar, legacyPlatformJar, ":allium-fabric-universal:stagePlatformJar",
            ":allium-neoforge:stagePlatformJar")
        fun staged(name: String) = layout.buildDirectory.file(name)
        from(zipTree(staged("platforms/legacy/Allium-Legacy-${project.version}.jar"))) { exclude("META-INF/MANIFEST.MF") }
        from(universalFabricMetadata)
        from(zipTree(fabricArtifact)) {
            exclude("fabric.mod.json", nestedCore)
            exclude("META-INF/MANIFEST.MF", "codes/castled/allium/minecraft/**", "codes/castled/allium/voting/**")
        }
        from(zipTree(staged("platforms/neoforge/Allium-NeoForge-${project.version}.jar"))) { exclude("META-INF/MANIFEST.MF") }
        // The Paper jar shades Hikari's slf4j-api. The universal jar must not carry it: every
        // host server provides slf4j, and a second copy on a mod loader's classpath breaks
        // NeoForge's classloader constraints.
        from(zipTree(staged("platforms/paper/Allium-Paper-${project.version}.jar"))) {
            exclude("META-INF/MANIFEST.MF", "org/slf4j/**")
        }
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        doLast {
            ZipFile(archiveFile.get().asFile).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                check(names.none { it.startsWith("META-INF/jars/allium-core-") }) { "Duplicate core in universal JAR" }
                val fabric = zip.getInputStream(zip.getEntry("fabric.mod.json")).reader().use {
                    JsonSlurper().parse(it) as Map<*, *>
                }
                for (jar in fabric["jars"] as List<*>) {
                    val path = (jar as Map<*, *>)["file"] as String
                    check(path in names) { "Missing Fabric dependency $path" }
                }
                ZipFile(sharedCoreJar.get().asFile).use { core ->
                    for (entry in core.entries().asSequence().filter { it.name.endsWith(".class") }) {
                        val actual = zip.getEntry(entry.name)
                        check(actual != null && actual.crc == entry.crc && actual.size == entry.size) {
                            "Missing or conflicting shared core class: ${entry.name}"
                        }
                    }
                }
                val required = listOf(
                    "plugin.yml", "fabric.mod.json", "META-INF/neoforge.mods.toml",
                    "codes/castled/allium/AlliumBootstrap.class",
                    "codes/castled/allium/PluginStart.class",
                    "codes/castled/allium/legacy/LegacyBukkitRuntime.class",
                    "codes/castled/allium/fabric/bootstrap/FabricBootstrap.class",
                    "codes/castled/allium/neoforge/AlliumNeoForge.class"
                )
                val missing = required.filter { it !in names }
                check(missing.isEmpty()) { "Allium-Universal is missing entries: $missing" }
            }
        }
    }

    // platformJars must also produce the universal jar: release builds invoke
    // platformJars directly without the root build task.
    tasks.named<Copy>("platformJars") {
        from(layout.buildDirectory.file("platforms/fabric/Allium-Fabric-${project.version}.jar"))
        from(layout.buildDirectory.file("platforms/neoforge/Allium-NeoForge-${project.version}.jar"))
        dependsOn(":allium-fabric-universal:stagePlatformJar", ":allium-neoforge:stagePlatformJar",
            universalPlatformJar)
    }

    tasks.named("build") { dependsOn(universalPlatformJar) }
}

// DiscordSRV's distribution bundles an older unrelocated SnakeYAML. The server
// supplies Bukkit's version first; reproduce that parent-library order in SDK tests.
tasks.withType<Test>().configureEach {
    doFirst {
        val peers = classpath.filter { it.name.startsWith("discordsrv-") }
        classpath = files(classpath.filter { !it.name.startsWith("discordsrv-") }, peers)
    }
}
