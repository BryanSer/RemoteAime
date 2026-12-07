package com.remoteaime.client

import com.remoteaime.config.ClientConnectionToken
import com.remoteaime.protocol.AgentEvent
import com.remoteaime.protocol.AGENT_PATH
import com.remoteaime.protocol.DEFAULT_SERVER_URL
import com.remoteaime.protocol.WriteCommand
import com.remoteaime.protocol.WriteStatus
import com.remoteaime.protocol.isValidDeviceId
import com.remoteaime.protocol.wireJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.net.InetAddress
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

fun main() {
    val configuration = try {
        ClientConfiguration.fromEnvironment()
    } catch (error: IllegalArgumentException) {
        System.err.println("[RemoteAime] ${error.message}")
        exitProcess(1)
    }
    val fileStore = CardFileStore(configuration.directory)
    println("[RemoteAime] 客户端正在启动")
    println("[RemoteAime] 目标文件为 JAR 同目录的 aime.txt")

    try {
        runBlocking {
            val client = HttpClient(CIO) {
                install(WebSockets) {
                    pingIntervalMillis = 15_000
                    maxFrameSize = 64 * 1024L
                }
            }
            val shutdownHook = Thread { cancel("进程正在退出") }
            Runtime.getRuntime().addShutdownHook(shutdownHook)
            try {
                var reconnectDelay = 1_000L
                while (isActive) {
                    try {
                        client.webSocket(
                            urlString = configuration.webSocketUrl,
                            request = {
                                header(HttpHeaders.Authorization, "Bearer ${configuration.token}")
                            },
                        ) {
                            val session = this
                            val snapshotMutex = Mutex()
                            var lastSnapshot = withContext(Dispatchers.IO) { fileStore.read() }
                            var lastReportNanos = System.nanoTime()
                            send(Frame.Text(wireJson.encodeToString<AgentEvent>(
                                AgentEvent.Hello(configuration.deviceId, configuration.displayName, lastSnapshot),
                            )))
                            reconnectDelay = 1_000L
                            println("[RemoteAime] 已连接，文件状态 ${lastSnapshot.status}")

                            coroutineScope {
                                val polling = launch {
                                    while (isActive) {
                                        delay(1_000)
                                        snapshotMutex.withLock {
                                            val snapshot = withContext(Dispatchers.IO) { fileStore.read() }
                                            val now = System.nanoTime()
                                            if (snapshot != lastSnapshot || now - lastReportNanos >= 5_000_000_000L) {
                                                session.send(Frame.Text(wireJson.encodeToString<AgentEvent>(AgentEvent.State(snapshot))))
                                                lastSnapshot = snapshot
                                                lastReportNanos = now
                                            }
                                        }
                                    }
                                }
                                try {
                                    for (frame in incoming) {
                                        if (frame !is Frame.Text) continue
                                        val command = wireJson.decodeFromString<WriteCommand>(frame.readText())
                                        snapshotMutex.withLock {
                                            val result = withContext(Dispatchers.IO) { fileStore.write(command) }
                                            session.send(Frame.Text(wireJson.encodeToString<AgentEvent>(result)))
                                            lastSnapshot = result.snapshot
                                            lastReportNanos = System.nanoTime()
                                            if (result.status == WriteStatus.SUCCESS) {
                                                println("[RemoteAime] 卡号已更新")
                                            } else {
                                                System.err.println("[RemoteAime] ${result.message ?: "卡号更新失败"}")
                                            }
                                        }
                                    }
                                } finally {
                                    polling.cancel()
                                }
                            }
                        }
                        println("[RemoteAime] 连接已断开")
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        System.err.println("[RemoteAime] 连接失败，请检查服务器地址、网络与客户端连接密钥。")
                    }
                    println("[RemoteAime] ${reconnectDelay / 1_000} 秒后重连")
                    delay(reconnectDelay)
                    reconnectDelay = (reconnectDelay * 2).coerceAtMost(15_000)
                }
            } finally {
                client.close()
                runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
            }
        }
    } catch (_: CancellationException) {
        println("[RemoteAime] 已停止")
    }
}

private data class ClientConfiguration(
    val directory: Path,
    val webSocketUrl: String,
    val token: String,
    val deviceId: String,
    val displayName: String,
) {
    companion object {
        fun fromEnvironment(): ClientConfiguration {
            val token = ClientConnectionToken.configured() ?: ClientConnectionToken.validate(promptForToken())
            val directory = jarDirectory()
            val hostName = environment("COMPUTERNAME")
                ?: environment("HOSTNAME")
                ?: runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("client")
            val displayName = environment("REMOTE_AIME_DEVICE_NAME") ?: hostName
            val deviceId = environment("REMOTE_AIME_DEVICE_ID")
                ?: sha256("$hostName\n$directory".toByteArray(StandardCharsets.UTF_8)).take(24)
            require(isValidDeviceId(deviceId)) { "REMOTE_AIME_DEVICE_ID 需要为 1–80 位字母、数字、连字符或下划线。" }
            val serverUrl = environment("REMOTE_AIME_SERVER_URL") ?: DEFAULT_SERVER_URL
            return ClientConfiguration(directory, agentUrl(serverUrl), token, deviceId, displayName)
        }

        private fun environment(name: String): String? = System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }

        private fun promptForToken(): String {
            val console = System.console()
            if (console != null) {
                val password = console.readPassword("[RemoteAime] 请输入客户端连接密钥：") ?: return ""
                return String(password).also { password.fill('\u0000') }.trim()
            }
            print("[RemoteAime] 请输入客户端连接密钥：")
            System.out.flush()
            return readlnOrNull()?.trim().orEmpty()
        }

        private fun jarDirectory(): Path {
            val location = Path.of(CardFileStore::class.java.protectionDomain.codeSource.location.toURI())
            return if (Files.isRegularFile(location)) location.toRealPath().parent else Path.of("").toRealPath()
        }

        private fun agentUrl(serverUrl: String): String {
            try {
                val base = URI(serverUrl)
                val scheme = when (base.scheme?.lowercase()) {
                    "http", "ws" -> "ws"
                    "https", "wss" -> "wss"
                    else -> throw IllegalArgumentException("服务器地址需要以 http:// 或 https:// 开头。")
                }
                require(!base.host.isNullOrBlank()) { "服务器地址缺少有效主机名。" }
                return URI(scheme, null, base.host, base.port, "${base.path.orEmpty().trimEnd('/')}$AGENT_PATH", null, null).toString()
            } catch (error: java.net.URISyntaxException) {
                throw IllegalArgumentException("服务器地址格式无效。", error)
            }
        }
    }
}
