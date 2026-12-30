import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.language.jvm.tasks.ProcessResources
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

plugins { java }

version = rootProject.version
base.archivesName.set("Allium-Fabric")
java.toolchain.languageVersion.set(JavaLanguageVersion.of(17))
tasks.withType<JavaCompile>().configureEach { options.release.set(8) }

val loaderVersion = providers.gradleProperty("fabricLoaderVersion").get()
repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/")
    maven("https://repo.faststats.dev/releases/")
}
dependencies {
    compileOnly("net.fabricmc:fabric-loader:$loaderVersion")
    // The mixin plugin API (compile only: Fabric Loader brings Mixin itself at runtime).
    compileOnly("net.fabricmc:sponge-mixin:0.17.3+mixin.0.8.7")
}

// FastStats core/config, shaded unrelocated into the staged Fabric jar. Gson is provided by
// Minecraft at runtime and excluded here; the bootstrap only uses stable JsonObject APIs.
val faststatsRuntime by configurations.creating {
    isCanBeConsumed = false
    exclude(group = "com.google.code.gson")
    exclude(group = "org.jspecify")
}
dependencies {
    add("faststatsRuntime", "dev.faststats.metrics:core:0.33.0")
    add("faststatsRuntime", "dev.faststats.metrics:config:0.33.0")
    add("compileOnly", "com.google.code.gson:gson:2.11.0")
    add("compileOnly", "org.slf4j:slf4j-api:2.0.16")
}
sourceSets.named("main") {
    compileClasspath += faststatsRuntime
}

fun adapterJar(projectPath: String, task: String): Provider<RegularFile> {
    return evaluationDependsOn(projectPath).tasks.named<AbstractArchiveTask>(task).flatMap { it.archiveFile }
}

val legacyJar = adapterJar(":allium-fabric-1.14", "remapJar")
val fabric1201Jar = adapterJar(":allium-fabric-1.20.1", "remapJar")
val fabric12111Jar = adapterJar(":allium-fabric-1.21.11", "remapJar")
val modernJar = adapterJar(":allium-fabric", "jar")
val adapters = listOf(legacyJar, fabric1201Jar, fabric12111Jar, modernJar)
val modVersion = version.toString()
// The allium-text classes (the hide policy engine and friends) every adapter compiles from source.
val sharedTextRoot = rootProject.file("allium-text/src/main/java")
val sharedTextClasses = fileTree(sharedTextRoot) { include("**/*.java") }.files
    .map { it.relativeTo(sharedTextRoot).invariantSeparatorsPath.removeSuffix(".java") }
val bootstrap = "codes.castled.allium.fabric.bootstrap.FabricBootstrap"

val prepareAdapters by tasks.registering {
    val output = layout.buildDirectory.dir("generated/adapters")
    inputs.files(adapters)
    inputs.property("loaderVersion", loaderVersion)
    inputs.property("modVersion", modVersion)
    inputs.property("bootstrap", bootstrap)
    outputs.dir(output)

    doLast {
        val directory = output.get().asFile
        directory.deleteRecursively()
        directory.mkdirs()
        val versions = linkedMapOf<String, List<String>>()
        val nested = mutableListOf<Map<String, String>>()

        for (adapter in adapters) {
            ZipFile(adapter.get().asFile).use { zip ->
                val metadata = zip.getInputStream(zip.getEntry("fabric.mod.json")).reader().use {
                    JsonSlurper().parse(it) as Map<*, *>
                }
                val dependencies = metadata["depends"] as Map<*, *>
                val entrypoint = ((metadata["entrypoints"] as Map<*, *>)["server"] as List<*>).single().toString()
                val commandApi = dependencies.keys.single { it.toString().startsWith("fabric-command") }.toString()
                val supported = dependencies["minecraft"]
                for (game in (supported as? List<*> ?: listOf(supported))) {
                    check(versions.put(game.toString(), listOf(entrypoint, commandApi)) == null) {
                        "Multiple Allium Fabric adapters claim Minecraft $game"
                    }
                }

                for (jar in metadata["jars"] as? List<*> ?: emptyList<Any>()) {
                    val path = (jar as Map<*, *>)["file"] as String
                    val target = directory.resolve(path)
                    target.parentFile.mkdirs()
                    check(!target.exists()) { "Duplicate Allium Fabric dependency $path" }
                    zip.getInputStream(zip.getEntry(path)).use { source ->
                        if (adapter == legacyJar) {
                            // These original 1.14 modules declare no game version and carry old mixins.
                            ZipInputStream(source).use { input ->
                                ZipOutputStream(target.outputStream()).use { outputZip ->
                                    while (true) {
                                        val entry = input.nextEntry ?: break
                                        outputZip.putNextEntry(ZipEntry(entry.name).apply { time = 0 })
                                        if (entry.name == "fabric.mod.json") {
                                            @Suppress("UNCHECKED_CAST")
                                            val module = JsonSlurper().parseText(input.readBytes().decodeToString())
                                                    as MutableMap<String, Any?>
                                            val requires = module["depends"] as? Map<*, *> ?: emptyMap<String, String>()
                                            module["depends"] = requires + ("minecraft" to ">=1.14 <1.15-")
                                            outputZip.write(JsonOutput.toJson(module).toByteArray())
                                        } else {
                                            input.copyTo(outputZip)
                                        }
                                        outputZip.closeEntry()
                                    }
                                }
                            }
                        } else {
                            target.outputStream().use { source.copyTo(it) }
                        }
                    }
                    nested.add(mapOf("file" to path))
                }
            }
        }

        val metadata = mapOf(
            "schemaVersion" to 1,
            "id" to "allium",
            "version" to modVersion,
            "name" to "Allium",
            "description" to "Essentials-style server utilities: homes, warps, teleports, economy, chat, mail and moderation. Runs on the server; vanilla clients need nothing installed.",
            "authors" to listOf("castledking"),
            "contact" to mapOf(
                "homepage" to "https://castled.codes",
                "issues" to "https://github.com/castledking/Allium/issues",
                "sources" to "https://github.com/castledking/Allium"
            ),
            "icon" to "assets/allium/icon.png",
            "environment" to "server",
            "entrypoints" to mapOf("server" to listOf(bootstrap)),
            "mixins" to listOf("allium-v1201.mixins.json", "allium-v12111.mixins.json", "allium-minecraft.mixins.json"),
            "depends" to mapOf("fabricloader" to ">=$loaderVersion", "minecraft" to ">=1.14 <26.5-", "java" to ">=8"),
            "jars" to nested,
            "custom" to mapOf("allium:adapters" to versions)
        )
        directory.resolve("fabric.mod.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(metadata)) + "\n")
        // One vanish mixin config per merged adapter, each with its own narrow package;
        // VanishMixinPlugin applies only the current game version's config (each adapter's
        // mixins were remapped for its own version).
        for (adapter in listOf("allium-v1201", "allium-v12111", "allium-minecraft")) {
            val pkg = when (adapter) {
                "allium-v1201" -> "codes.castled.allium.fabric.v1201.mixin"
                "allium-v12111" -> "codes.castled.allium.fabric.v12111.mixin"
                else -> "codes.castled.allium.minecraft.mixin"
            }
            val mixins = mapOf(
                "required" to true,
                "minVersion" to "0.8",
                "package" to pkg,
                "compatibilityLevel" to "JAVA_17",
                "plugin" to "codes.castled.allium.fabric.bootstrap.VanishMixinPlugin",
                "mixins" to listOf("ChunkMapVanishMixin", "TrackedEntityVanishMixin"),
                "injectors" to mapOf("defaultRequire" to 1)
            )
            directory.resolve("$adapter.mixins.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(mixins)) + "\n")
        }
    }
}

// FastStats token, injected at build time (CI secret FASTSTATS_TOKEN, -Pfaststats.token, or
// the git-ignored faststats.token file in the root project). Empty means FastStats is disabled.
// Generated into its own directory: this module has no resources of its own, so a plain
// processResources doLast would be skipped as NO-SOURCE.
val faststatsToken = providers.environmentVariable("FASTSTATS_TOKEN")
    .orElse(providers.gradleProperty("faststats.token"))
    .orElse(providers.fileContents(rootProject.layout.projectDirectory.file("faststats.token")).asText.map { it.trim() })
    .orElse("")
val faststatsTokenFile = layout.buildDirectory.file("generated/faststats-token/META-INF/faststats/allium.token")
val writeFaststatsToken by tasks.registering {
    inputs.property("faststatsToken", faststatsToken)
    outputs.file(faststatsTokenFile)
    doLast {
        val file = faststatsTokenFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText(faststatsToken.get())
    }
}

tasks.named<ProcessResources>("processResources") {
    dependsOn(writeFaststatsToken)
    from(faststatsTokenFile.map { it.asFile.parentFile.parentFile.parentFile }) {
        include("META-INF/faststats/allium.token")
    }
}

tasks.jar {
    dependsOn(prepareAdapters)
    from(prepareAdapters)
    from({ faststatsRuntime.map(::zipTree) }) {
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        exclude("module-info.class")
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    }
    from(rootProject.layout.projectDirectory.dir("addons/voting/core/src/main/resources"))
    // The icon launchers and Mod Menu show for Allium.
    from(rootProject.layout.projectDirectory.dir("platforms/icon"))
    from(rootProject.layout.projectDirectory.dir("src/main/resources")) {
        include(
            "config.yml",
            "lang/*.yml",
            "modules/*.yml",
            "info.txt",
            "rules.txt",
            "motd.txt",
            "custom.txt",
            "broadcasts.txt",
            "itemdb.yml.gz", "kits/starter.yml", "changelogs/*.md"
        )
        into("allium-defaults")
    }
    // Command and usage-line descriptions for /help and usage cards.
    from(rootProject.layout.projectDirectory.file("src/main/resources/command-usages.tsv"))
    for (adapter in adapters) {
        from(adapter.map { zipTree(it) }) {
            include("codes/**")
            // Shared Java 8 code is compiled into every adapter; one copy, from the 1.14 adapter, serves them all.
            if (adapter != legacyJar) {
                exclude("codes/castled/allium/portable/**")
                // Commands using allium-core are omitted from the 1.14 adapter.
                // those come from the 1.20.1 adapter, whose Java 17 classes every newer server can load.
                if (adapter == fabric1201Jar) {
                    exclude { it.path.startsWith("codes/castled/allium/brigadier/") &&
                        !it.name.startsWith("NativeKitCommands") && !it.name.startsWith("NativeGive") && !it.name.startsWith("NativePowerTool")
                        && !it.name.startsWith("NativeXpBottleCommands") && !it.name.startsWith("NativeChequeCommands") }
                } else {
                    exclude("codes/castled/allium/brigadier/**")
                }
                for (shared in sharedTextClasses) exclude("$shared.class", "$shared\$*.class")
            }
        }
    }
    duplicatesStrategy = DuplicatesStrategy.FAIL
}

tasks.register<Copy>("stagePlatformJar") {
    from(tasks.jar.flatMap { it.archiveFile })
    into(rootProject.layout.buildDirectory.dir("platforms/fabric"))
}
