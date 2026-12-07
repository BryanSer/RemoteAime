package com.remoteaime.server

import com.remoteaime.protocol.AgentEvent
import com.remoteaime.protocol.ApiError
import com.remoteaime.protocol.CardChange
import com.remoteaime.protocol.DeviceView
import com.remoteaime.protocol.FileSnapshot
import com.remoteaime.protocol.FileStatus
import com.remoteaime.protocol.HistoryEntry
import com.remoteaime.protocol.MISSING_FILE_VERSION
import com.remoteaime.protocol.WriteCommand
import com.remoteaime.protocol.WriteStatus
import com.remoteaime.protocol.isValidCard
import com.remoteaime.protocol.wireJson
import io.ktor.http.HttpStatusCode
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

internal data class WriteFailure(val status: HttpStatusCode, val body: ApiError)

internal sealed interface WriteReply {
    data class Saved(val device: DeviceView) : WriteReply
    data class Failed(val failure: WriteFailure) : WriteReply
}

internal class DeviceRegistry(private val store: DeviceStore) {
    private val log = LoggerFactory.getLogger(DeviceRegistry::class.java)
    private val lock = Mutex()
    private val devices = store.load().toMutableMap()
    private val connections = mutableMapOf<String, Connection>()
    private var needsSaving = false

    class Connection(val id: String, val socket: DefaultWebSocketSession) {
        var pending: PendingWrite? = null
    }

    class PendingWrite(val command: WriteCommand) {
        val reply = CompletableDeferred<WriteReply>()
    }

    suspend fun list(): List<DeviceView> = lock.withLock {
        devices.map { (id, _) -> view(id) }
            .sortedWith(compareByDescending<DeviceView> { it.online }.thenBy { it.name }.thenBy { it.id })
    }

    suspend fun history(id: String): List<HistoryEntry>? = lock.withLock { devices[id]?.history }

    suspend fun connect(
        hello: AgentEvent.Hello,
        socket: DefaultWebSocketSession,
    ): Connection? = lock.withLock {
        if (hello.deviceId in connections) return null
        val connection = Connection(hello.deviceId, socket)
        observe(connection.id, hello.displayName, hello.snapshot)
        connections[connection.id] = connection
        connection
    }

    suspend fun disconnect(connection: Connection) = withContext(NonCancellable) {
        lock.withLock {
            if (connections[connection.id] !== connection) return@withLock
            connections.remove(connection.id)
            connection.pending?.reply?.complete(
                failure(HttpStatusCode.ServiceUnavailable, "disconnected", "设备已断开，结果待重新连接后确认。")
            )
            connection.pending = null
        }
    }

    suspend fun onState(connection: Connection, snapshot: FileSnapshot) = lock.withLock {
        if (connections[connection.id] === connection) {
            observe(connection.id, devices.getValue(connection.id).name, snapshot)
        }
    }

    suspend fun onResult(connection: Connection, result: AgentEvent.Result): Boolean = lock.withLock {
        if (connections[connection.id] !== connection) return false
        val pending = connection.pending ?: return false
        if (result.requestId != pending.command.requestId) return false
        if (result.status == WriteStatus.SUCCESS && result.snapshot.card != pending.command.card) return false

        val historySaved = observe(connection.id, devices.getValue(connection.id).name, result.snapshot)
        val reply = when (result.status) {
            WriteStatus.SUCCESS -> if (historySaved) {
                WriteReply.Saved(view(connection.id))
            } else {
                failure(HttpStatusCode.InternalServerError, "history_unavailable", "设备卡号已保存，服务器暂时无法保存历史。")
            }
            WriteStatus.CONFLICT ->
                failure(HttpStatusCode.Conflict, "changed", "设备上的文件已更新，请刷新后再试。")
            WriteStatus.FILE_ERROR ->
                failure(HttpStatusCode.UnprocessableEntity, "file_error", result.message ?: "客户端无法保存文件。")
        }
        connection.pending = null
        pending.reply.complete(reply)
        true
    }

    suspend fun write(id: String, change: CardChange): WriteReply {
        val (connection, pending) = lock.withLock {
            val device = devices[id]
                ?: return failure(HttpStatusCode.NotFound, "device_missing", "找不到这台设备。")
            val online = connections[id]
                ?: return failure(HttpStatusCode.ServiceUnavailable, "offline", "设备离线，无法保存卡号。")
            if (online.pending != null) {
                return failure(HttpStatusCode.Conflict, "busy", "设备正在处理另一条修改，请稍后再试。")
            }
            if (device.snapshot.version != change.expectedVersion) {
                return failure(HttpStatusCode.Conflict, "changed", "设备上的文件已更新，请刷新后再试。")
            }
            val write = PendingWrite(WriteCommand(UUID.randomUUID().toString(), change.card, change.expectedVersion))
            online.pending = write
            online to write
        }

        // A disappearing browser must not release the device while the client still owns the write.
        return withContext(NonCancellable) {
            val reply = withTimeoutOrNull(8_000) {
                try {
                    connection.socket.send(Frame.Text(wireJson.encodeToString(pending.command)))
                    pending.reply.await()
                } catch (cancelled: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw cancelled
                    failure(HttpStatusCode.ServiceUnavailable, "disconnected", "设备已断开，结果待重新连接后确认。")
                } catch (_: IllegalStateException) {
                    failure(HttpStatusCode.ServiceUnavailable, "disconnected", "设备已断开，结果待重新连接后确认。")
                } catch (_: IOException) {
                    failure(HttpStatusCode.ServiceUnavailable, "disconnected", "设备已断开，结果待重新连接后确认。")
                }
            }
            if (reply == null || !pending.reply.isCompleted) {
                connection.socket.cancel()
                disconnect(connection)
            }
            reply ?: failure(HttpStatusCode.GatewayTimeout, "timeout", "设备未及时确认，结果待重新连接后确认。")
        }
    }

    private fun view(id: String): DeviceView {
        val device = devices.getValue(id)
        return DeviceView(id, device.name, id in connections, device.snapshot)
    }

    private suspend fun observe(id: String, name: String, snapshot: FileSnapshot): Boolean {
        val previous = devices[id]
        var history = previous?.history.orEmpty()
        val card = snapshot.card
        if (card != null && card != previous?.snapshot?.card) {
            history = listOf(HistoryEntry(card, Instant.now().toEpochMilli())) + history.filter { it.card != card }
        }
        val current = SavedDevice(name, snapshot, history)
        if (previous != current) {
            devices[id] = current
            needsSaving = true
        }
        if (needsSaving) {
            try {
                withContext(Dispatchers.IO) { store.save(devices) }
                needsSaving = false
            } catch (_: IOException) {
                log.warn("Could not save device history.")
            }
        }
        return !needsSaving
    }

    private fun failure(status: HttpStatusCode, code: String, message: String): WriteReply.Failed =
        WriteReply.Failed(WriteFailure(status, ApiError(code, message)))
}

internal fun validSnapshot(snapshot: FileSnapshot): Boolean = when (snapshot.status) {
    FileStatus.READY ->
        snapshot.card?.let(::isValidCard) == true &&
            snapshot.version?.let { it.length == 64 && it.all { char -> char in 'a'..'f' || char in '0'..'9' } } == true
    FileStatus.MISSING -> snapshot.card == null && snapshot.version == MISSING_FILE_VERSION
    FileStatus.INVALID, FileStatus.UNREADABLE -> snapshot.card == null && snapshot.version == null
}
