package com.remoteaime.server

import com.remoteaime.protocol.FileSnapshot
import com.remoteaime.protocol.HistoryEntry
import com.remoteaime.protocol.wireJson
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import kotlinx.serialization.Serializable

@Serializable
internal data class SavedDevice(
    val name: String,
    val snapshot: FileSnapshot,
    val history: List<HistoryEntry> = emptyList(),
)

internal class DeviceStore(private val directory: Path) {
    private val stateFile = directory.resolve("devices.json")

    fun load(): Map<String, SavedDevice> {
        val json = try {
            Files.readString(stateFile)
        } catch (_: NoSuchFileException) {
            return emptyMap()
        }
        try {
            return wireJson.decodeFromString(json)
        } catch (_: IllegalArgumentException) {
            throw IOException("设备历史文件格式无效。请检查服务器数据目录中的 devices.json。")
        }
    }

    fun save(devices: Map<String, SavedDevice>) {
        val temporary = Files.createTempFile(directory, "devices-", ".tmp")
        try {
            val bytes = ByteBuffer.wrap(wireJson.encodeToString(devices).encodeToByteArray())
            FileChannel.open(temporary, WRITE).use { channel ->
                while (bytes.hasRemaining()) channel.write(bytes)
                channel.force(true)
            }
            try {
                Files.move(temporary, stateFile, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, stateFile, REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
