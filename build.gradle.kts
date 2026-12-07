import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin
import java.net.URI
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    kotlin("multiplatform") version "2.4.20"
    kotlin("plugin.serialization") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
    id("org.jetbrains.compose") version "1.13.0"
    id("com.gradleup.shadow") version "9.2.2" apply false
}

group = "com.remoteaime"
version = "1.0.0"

val ktorVersion = "3.6.2"

val localSettings = Properties().apply {
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) localFile.inputStream().use(::load)
}
val publicBuild = providers.gradleProperty("remoteAime.publicBuild")
    .map { value ->
        value.toBooleanStrictOrNull()
            ?: throw GradleException("remoteAime.publicBuild must be true or false.")
    }
    .getOrElse(false)
val buildVariant = if (publicBuild) "public" else "local"
val releaseDirectory = if (publicBuild) "public-release" else "release"
val embeddedClientToken = if (publicBuild) null else
    localSettings.getProperty("remoteAime.clientToken")?.takeIf { it.isNotEmpty() }
val jvmConfigDirectory = layout.buildDirectory.dir("generated/jvm-config/$buildVariant")
val clientTokenResourcePath = "com/remoteaime/config/client-token.txt"

val generateJvmConfig by tasks.registering {
    val fingerprint = embeddedClientToken?.let { token ->
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    } ?: "none"
    inputs.property("variant", buildVariant)
    inputs.property("clientTokenFingerprint", fingerprint)
    outputs.dir(jvmConfigDirectory)
    // Local credentials must stay out of shared Gradle build caches.
    outputs.cacheIf { false }
    doLast {
        val directory = jvmConfigDirectory.get().asFile
        check(!directory.exists() || directory.deleteRecursively()) {
            "Could not clear generated JVM configuration."
        }
        embeddedClientToken?.let { token ->
            require(token.length <= 256 && token.matches(Regex("[A-Za-z0-9._~+/-]+=*"))) {
                "remoteAime.clientToken must use HTTP Bearer token characters and contain at most 256 characters."
            }
            directory.resolve(clientTokenResourcePath).apply {
                parentFile.mkdirs()
                writeText(token, Charsets.UTF_8)
            }
        }
        directory.mkdirs()
    }
}

val useSystemNode = providers.gradleProperty("remoteAime.useSystemNode")
    .orElse(localSettings.getProperty("remoteAime.useSystemNode", "false"))
if (useSystemNode.get().toBoolean()) {
    plugins.withType<NodeJsPlugin> { extensions.getByType<NodeJsEnvSpec>().download.set(false) }
    plugins.withType<WasmNodeJsPlugin> { extensions.getByType<WasmNodeJsEnvSpec>().download.set(false) }
}

composeCompiler {
    targetKotlinPlatforms.set(setOf(KotlinPlatformType.js, KotlinPlatformType.wasm))
}

kotlin {
    jvm {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
        compilations {
            val main by getting
            val server by creating {
                associateWith(main)
            }
            val client by creating {
                associateWith(main)
            }
            val clientTest by creating {
                associateWith(main)
                associateWith(client)
            }
            testRuns.create("client") {
                setExecutionSourceFrom(clientTest)
            }
        }
    }
    js {
        outputModuleName.set("remoteaime")
        compilerOptions.freeCompilerArgs.add("-Xklib-relative-path-base=${rootProject.projectDir.canonicalPath}")
        browser {
            commonWebpackConfig {
                outputFileName = "remoteaime.js"
                sourceMaps = false
                devtool = null
            }
        }
        binaries.executable()
    }
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName.set("remoteaime")
        compilerOptions.freeCompilerArgs.add("-Xklib-relative-path-base=${rootProject.projectDir.canonicalPath}")
        browser {
            commonWebpackConfig {
                outputFileName = "remoteaime.js"
                sourceMaps = false
                devtool = null
            }
        }
        binaries.executable()
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmMain.dependencies {
            implementation("org.slf4j:slf4j-simple:2.0.17")
        }
        val jvmServer by getting {
            dependencies {
                implementation("io.ktor:ktor-server-cio:$ktorVersion")
                implementation("io.ktor:ktor-server-websockets:$ktorVersion")
                implementation("io.ktor:ktor-server-content-negotiation:$ktorVersion")
                implementation("io.ktor:ktor-server-auth:$ktorVersion")
                implementation("io.ktor:ktor-serialization-kotlinx-json:$ktorVersion")
            }
        }
        val jvmClient by getting {
            dependencies {
                implementation("io.ktor:ktor-client-cio:$ktorVersion")
                implementation("io.ktor:ktor-client-websockets:$ktorVersion")
            }
        }
        val jvmClientTest by getting {
            dependencies {
                implementation(kotlin("test-junit"))
            }
        }
        webMain.dependencies {
            implementation("org.jetbrains.compose.runtime:runtime:1.13.0")
            implementation("org.jetbrains.compose.foundation:foundation:1.13.0")
            implementation("org.jetbrains.compose.material:material:1.13.0")
            implementation("org.jetbrains.kotlinx:kotlinx-browser:0.5.0")
            implementation("io.ktor:ktor-client-core:$ktorVersion")
            implementation("io.ktor:ktor-client-js:$ktorVersion")
        }
    }
}

compose.resources {
    generateResClass = never
}

tasks.withType<JavaCompile>().configureEach {
    sourceCompatibility = "17"
    targetCompatibility = "17"
}

val jvmTarget = kotlin.targets.getByName("jvm")
val jvmMain = jvmTarget.compilations.getByName("main")

val webDistribution = tasks.named("composeCompatibilityBrowserDistribution")
val checkWebPrivacy by tasks.registering {
    group = "verification"
    description = "Reject local build paths in browser publication files."
    dependsOn(webDistribution)
    inputs.files(webDistribution)
    doLast {
        val privatePaths = listOf(rootProject.projectDir.canonicalPath, System.getProperty("user.home"))
            .flatMap { listOf(it, it.replace('\\', '/'), it.replace("\\", "\\\\")) }
            .filter { it.length > 3 }
        val absoluteScriptName = Regex("""\b_scriptName\s*=\s*["']file:""")
        inputs.files.asFileTree.filter { it.isFile }.forEach { file ->
            val text = file.readBytes().toString(Charsets.UTF_8)
            check(privatePaths.none(text::contains) && !absoluteScriptName.containsMatchIn(text)) {
                "Browser publication contains a local build path in ${file.name}."
            }
        }
    }
}

fun registerAppJar(role: String, entryPoint: String) = tasks.register<ShadowJar>("${role}Jar") {
    val compilation = jvmTarget.compilations.getByName(role)
    dependsOn(jvmMain.compileTaskProvider, compilation.compileTaskProvider, generateJvmConfig)
    inputs.property("variant", buildVariant)
    archiveFileName.set("remoteaime-$role.jar")
    destinationDirectory.set(layout.buildDirectory.dir("apps/$buildVariant"))
    from(jvmMain.output.allOutputs)
    from(compilation.output.allOutputs)
    from(jvmConfigDirectory)
    val runtime = project.configurations.getByName(compilation.runtimeDependencyConfigurationName!!)
    configurations = listOf(runtime)
    // Associated compilations add class directories to the runtime configuration, including absent Java outputs.
    includedDependencies.setFrom(runtime.filter { it.isFile && it.extension == "jar" })
    manifest.attributes["Main-Class"] = entryPoint
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    filesMatching("META-INF/services/**") {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    outputs.cacheIf { publicBuild }
    doLast {
        if (publicBuild) {
            ZipFile(archiveFile.get().asFile).use { archive ->
                check(archive.getEntry(clientTokenResourcePath) == null) {
                    "Public distribution must not contain a bundled client token."
                }
            }
        }
    }
}

val serverJar = registerAppJar("server", "com.remoteaime.server.ServerMainKt").apply {
    configure {
        dependsOn(checkWebPrivacy)
        from(webDistribution) {
            into("web")
            exclude("**/*.map")
        }
    }
}
val clientJar = registerAppJar("client", "com.remoteaime.client.ClientMainKt")

val serverUrl = if (publicBuild) providers.provider { "http://localhost:18765" } else
    providers.gradleProperty("remoteAime.serverUrl")
        .orElse(localSettings.getProperty("remoteAime.serverUrl", "http://localhost:18765"))

val generateLaunchers by tasks.registering(Copy::class) {
    inputs.property("serverUrl", serverUrl)
    from(layout.projectDirectory.dir("launchers"))
    into(layout.buildDirectory.dir("generated/launchers/$buildVariant"))
    doFirst {
        val url = serverUrl.get()
        val uri = runCatching { URI(url) }.getOrNull()
        require(uri != null && uri.scheme == "http" && uri.host != null &&
            (uri.port == -1 || uri.port in 1..65535) &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath in listOf("", "/") && url.matches(Regex("[A-Za-z0-9.:/\\[\\]-]+"))) {
            "remoteAime.serverUrl must be an HTTP server origin, for example http://localhost:18765"
        }
    }
    filter { line -> line.replace("http://localhost:18765", serverUrl.get().trimEnd('/')) }
    filePermissions { unix("rwxr-xr-x") }
}

val packageServer by tasks.registering(Sync::class) {
    dependsOn(serverJar, generateLaunchers)
    from(serverJar.flatMap { it.archiveFile })
    from(generateLaunchers) { include("start-server.*") }
    into(layout.buildDirectory.dir("$releaseDirectory/server"))
}
val packageClient by tasks.registering(Sync::class) {
    dependsOn(clientJar, generateLaunchers)
    from(clientJar.flatMap { it.archiveFile })
    from(generateLaunchers) { include("start-client.*") }
    into(layout.buildDirectory.dir("$releaseDirectory/client"))
}

tasks.register("packageApps") {
    group = "distribution"
    description = "Build both runnable JAR distributions, including the self-hosted web UI."
    dependsOn(packageServer, packageClient)
}

tasks.named("check") {
    dependsOn("jvmClientTest")
}
