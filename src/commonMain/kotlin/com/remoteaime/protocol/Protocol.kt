package com.remoteaime.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val DEFAULT_SERVER_URL = "http://localhost:18765"
const val AGENT_PATH = "/agent"
const val MISSING_FILE_VERSION = "missing"

fun isValidCard(card: String): Boolean =
    card.length == 20 && card.all { it in '0'..'9' }

fun isValidDeviceId(id: String): Boolean =
    id.length in 1..80 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_" }

val wireJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
enum class FileStatus { READY, MISSING, INVALID, UNREADABLE }

@Serializable
data class FileSnapshot(
    val status: FileStatus,
    val card: String? = null,
    val version: String? = null,
)

@Serializable
data class DeviceView(
    val id: String,
    val name: String,
    val online: Boolean,
    val snapshot: FileSnapshot,
)

@Serializable
data class HistoryEntry(val card: String, val lastUsedAt: Long)

@Serializable
data class CardChange(val card: String, val expectedVersion: String)

@Serializable
data class ApiError(val code: String, val message: String)

@Serializable
data class WriteCommand(val requestId: String, val card: String, val expectedVersion: String)

@Serializable
enum class WriteStatus { SUCCESS, CONFLICT, FILE_ERROR }

@Serializable
sealed interface AgentEvent {
    @Serializable
    @SerialName("hello")
    data class Hello(val deviceId: String, val displayName: String, val snapshot: FileSnapshot) : AgentEvent

    @Serializable
    @SerialName("state")
    data class State(val snapshot: FileSnapshot) : AgentEvent

    @Serializable
    @SerialName("result")
    data class Result(
        val requestId: String,
        val status: WriteStatus,
        val snapshot: FileSnapshot,
        val message: String? = null,
    ) : AgentEvent
}
