package com.remoteaime.server

import com.remoteaime.config.ClientConnectionToken
import com.remoteaime.protocol.DEFAULT_SERVER_URL
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import java.io.IOException
import java.net.URI
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.isNotEmpty() && !args.contentEquals(arrayOf("--print-client-token"))) {
        System.err.println("Usage: java -jar remoteaime-server.jar [--print-client-token]")
        exitProcess(2)
    }
    try {
        val directory = System.getenv("REMOTE_AIME_DATA_DIR")?.takeIf { it.isNotBlank() }?.let(Path::of)
            ?: Path.of(System.getProperty("user.home"), ".remoteaime")
        Files.createDirectories(directory)
        if (args.isNotEmpty()) {
            println(clientToken(directory))
            return
        }

        val settings = ServerSettings.load()
        FileChannel.open(directory.resolve("server.lock"), CREATE, WRITE).use { lockFile ->
            val lock = lockFile.tryLock() ?: throw IOException("该数据目录已被另一台服务器进程使用。")
            lock.use {
                val token = clientToken(directory)
                val registry = DeviceRegistry(DeviceStore(directory))
                println("RemoteAime listening on TCP port ${settings.port}.")
                println("Run with --print-client-token to retrieve the client connection token.")
                embeddedServer(CIO, host = settings.bindHost, port = settings.port) {
                    remoteAime(settings, token, registry)
                }.start(wait = true)
            }
        }
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        exitProcess(2)
    } catch (error: IOException) {
        System.err.println(error.message)
        exitProcess(1)
    }
}

internal data class ServerSettings(val bindHost: String, val port: Int, val allowedHosts: Set<String>) {
    companion object {
        fun load(): ServerSettings {
            val value = System.getenv("REMOTE_AIME_SERVER_URL")?.takeIf { it.isNotBlank() } ?: DEFAULT_SERVER_URL
            val uri = try {
                URI(value)
            } catch (_: java.net.URISyntaxException) {
                throw IllegalArgumentException("REMOTE_AIME_SERVER_URL 必须是带主机名的 HTTP 地址。")
            }
            require(
                uri.scheme.equals("http", ignoreCase = true) && uri.host != null && uri.userInfo == null &&
                    uri.query == null && uri.fragment == null && uri.path in listOf("", "/") &&
                    (uri.port == -1 || uri.port in 1..65535)
            ) {
                "REMOTE_AIME_SERVER_URL 必须是带主机名的 HTTP 地址。"
            }
            val port = uri.port.takeUnless { it == -1 } ?: 80
            val bindHost = System.getenv("REMOTE_AIME_BIND_HOST")?.takeIf { it.isNotBlank() } ?: "0.0.0.0"
            val names = setOf(uri.host.lowercase(), "localhost", "127.0.0.1", "[::1]")
            val hosts = if (port == 80) names + names.map { "$it:80" } else names.map { "$it:$port" }.toSet()
            return ServerSettings(bindHost, port, hosts)
        }
    }
}

private fun clientToken(directory: Path): String {
    ClientConnectionToken.configured()?.let { return it }

    val tokenFile = directory.resolve("client-token")
    val existing = try {
        Files.readString(tokenFile).trim()
    } catch (_: NoSuchFileException) {
        null
    }
    if (existing != null) {
        require(existing.matches(Regex("[A-Za-z0-9_-]{43}"))) { "服务器客户端令牌文件格式无效。" }
        return existing
    }

    val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
    val temporary = Files.createTempFile(directory, "client-token-", ".tmp")
    try {
        if ("posix" in temporary.fileSystem.supportedFileAttributeViews()) {
            Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
        }
        Files.writeString(temporary, "$token\n")
        return try {
            Files.move(temporary, tokenFile)
            token
        } catch (_: FileAlreadyExistsException) {
            clientToken(directory)
        }
    } finally {
        Files.deleteIfExists(temporary)
    }
}
