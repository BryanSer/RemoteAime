package com.remoteaime.server

import com.remoteaime.protocol.AGENT_PATH
import com.remoteaime.protocol.AgentEvent
import com.remoteaime.protocol.ApiError
import com.remoteaime.protocol.CardChange
import com.remoteaime.protocol.isValidCard
import com.remoteaime.protocol.isValidDeviceId
import com.remoteaime.protocol.wireJson
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.bearer
import io.ktor.server.http.content.resolveResource
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.readBuffer
import io.ktor.websocket.CloseReason
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import java.security.MessageDigest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray

internal fun Application.remoteAime(settings: ServerSettings, clientToken: String, registry: DeviceRegistry) {
    install(ContentNegotiation) { json(wireJson) }
    install(WebSockets) {
        pingPeriodMillis = 5_000
        timeoutMillis = 10_000
        maxFrameSize = 16_384
    }
    install(Authentication) {
        bearer("client-token") {
            authenticate { credential ->
                if (MessageDigest.isEqual(clientToken.encodeToByteArray(), credential.token.encodeToByteArray())) {
                    UserIdPrincipal("client")
                } else {
                    null
                }
            }
        }
    }

    intercept(ApplicationCallPipeline.Plugins) {
        val host = call.request.headers[HttpHeaders.Host]?.lowercase()
        if (host !in settings.allowedHosts) {
            call.respond(HttpStatusCode.Forbidden, ApiError("host", "请使用配置中的服务器地址访问。"))
            finish()
        }
    }

    routing {
        route("/api/devices") {
            get {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(registry.list())
            }
            get("/{id}/history") {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                val history = registry.history(call.parameters["id"].orEmpty())
                if (history == null) {
                    call.respond(HttpStatusCode.NotFound, ApiError("device_missing", "找不到这台设备。"))
                } else {
                    call.respond(history)
                }
            }
            post("/{id}/card") {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                val origin = call.request.headers[HttpHeaders.Origin]
                val host = call.request.headers[HttpHeaders.Host]
                if (origin != null && !origin.equals("http://$host", ignoreCase = true)) {
                    call.respond(HttpStatusCode.Forbidden, ApiError("origin", "请从服务器上的管理页面提交修改。"))
                    return@post
                }
                val change = call.receiveCardChange()
                if (change == null || !isValidCard(change.card) || change.expectedVersion.length !in 1..64) {
                    call.respond(HttpStatusCode.BadRequest, ApiError("invalid_card", "请输入 20 位数字并刷新设备状态后再试。"))
                    return@post
                }
                when (val reply = registry.write(call.parameters["id"].orEmpty(), change)) {
                    is WriteReply.Saved -> call.respond(reply.device)
                    is WriteReply.Failed -> call.respond(reply.failure.status, reply.failure.body)
                }
            }
        }
        authenticate("client-token") {
            webSocket(AGENT_PATH) { serveAgent(registry) }
        }
        get("/") {
            val page = call.resolveResource("index.html", "web")
            if (page == null) call.respond(HttpStatusCode.NotFound) else call.respond(page)
        }
        staticResources("/", "web", index = null) {
            contentType { resource ->
                when (resource.path.substringAfterLast('.')) {
                    "wasm" -> ContentType("application", "wasm")
                    "mjs" -> ContentType.Application.JavaScript
                    else -> null
                }
            }
        }
    }
}

private suspend fun ApplicationCall.receiveCardChange(): CardChange? {
    if (!request.contentType().match(ContentType.Application.Json)) return null
    val bytes = receiveChannel().readBuffer(1_025L).readByteArray()
    if (bytes.size > 1_024) return null
    return try {
        wireJson.decodeFromString(bytes.decodeToString(throwOnInvalidSequence = true))
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
}

private suspend fun DefaultWebSocketSession.serveAgent(registry: DeviceRegistry) {
    val hello = withTimeoutOrNull(5_000) {
        incoming.receiveCatching().getOrNull()?.agentEvent() as? AgentEvent.Hello
    }
    if (hello == null || !isValidDeviceId(hello.deviceId) || hello.displayName.isBlank() ||
        hello.displayName.length > 80 || hello.displayName.any { it.isISOControl() } || !validSnapshot(hello.snapshot)
    ) {
        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Invalid device registration"))
        return
    }
    val connection = registry.connect(hello, this)
    if (connection == null) {
        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Device ID already connected"))
        return
    }
    try {
        for (frame in incoming) {
            when (val event = frame.agentEvent()) {
                is AgentEvent.State -> if (validSnapshot(event.snapshot)) {
                    registry.onState(connection, event.snapshot)
                    continue
                }
                is AgentEvent.Result -> if (validSnapshot(event.snapshot) && registry.onResult(connection, event)) {
                    continue
                }
                else -> Unit
            }
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Invalid device message"))
            break
        }
    } finally {
        registry.disconnect(connection)
    }
}

private fun Frame.agentEvent(): AgentEvent? {
    if (this !is Frame.Text) return null
    return try {
        wireJson.decodeFromString(readText())
    } catch (_: IllegalArgumentException) {
        null
    }
}
