package com.remoteaime.web

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.Card
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.TextFieldDefaults
import androidx.compose.material.Typography
import androidx.compose.material.lightColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.LoadedFont
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.ComposeViewport
import com.remoteaime.protocol.ApiError
import com.remoteaime.protocol.CardChange
import com.remoteaime.protocol.DeviceView
import com.remoteaime.protocol.FileStatus
import com.remoteaime.protocol.HistoryEntry
import com.remoteaime.protocol.isValidCard
import com.remoteaime.protocol.wireJson
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.js.Js
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlin.time.Clock

private val Ink = Color(0xFF172A3A)
private val Muted = Color(0xFF6B7B89)
private val Teal = Color(0xFF176C66)
private val Line = Color(0xFFE2E8EC)
private val Background = Color(0xFFF3F6F8)
private val PaleTeal = Color(0xFFEDF6F2)
private val Amber = Color(0xFF946326)
private val Red = Color(0xFFAE3D45)

@OptIn(ExperimentalTextApi::class)
fun main() {
    ComposeViewport(viewportContainerId = "composeApp") {
        var family by remember { mutableStateOf<FontFamily?>(null) }
        LaunchedEffect(Unit) {
            val loader = HttpClient(Js) {
                install(HttpTimeout) { requestTimeoutMillis = 12_000 }
            }
            try {
                val response = loader.get("${window.location.origin}/fonts/noto_sans_sc.ttf")
                check(response.status.value == 200)
                val bytes = response.body<ByteArray>()
                family = FontFamily(LoadedFont("remoteaime-noto-sans-sc", { bytes }, FontWeight.Normal, FontStyle.Normal))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                family = FontFamily.SansSerif
            } finally {
                loader.close()
            }
        }
        if (family != null) {
            DisposableEffect(Unit) {
                document.getElementById("boot")?.remove()
                onDispose { }
            }
            MaterialTheme(
                colors = lightColors(
                    primary = Teal,
                    secondary = Teal,
                    background = Background,
                    surface = Color.White,
                    onPrimary = Color.White,
                    onSurface = Ink,
                    onBackground = Ink,
                    error = Red,
                ),
                typography = Typography(defaultFontFamily = family!!),
            ) {
                RemoteAimeApp()
            }
        }
    }
}

private class RemoteApi {
    private val origin = window.location.origin
    private val http = HttpClient(Js) {
        install(HttpTimeout) { requestTimeoutMillis = 12_000 }
    }

    suspend fun devices(): List<DeviceView> {
        val response = http.get("$origin/api/devices")
        check(response.status.value == 200) { "暂时无法读取设备，请稍后重试。" }
        return wireJson.decodeFromString(response.bodyAsText())
    }

    suspend fun history(id: String): List<HistoryEntry> {
        val response = http.get("$origin/api/devices/$id/history")
        check(response.status.value == 200) { "暂时无法读取历史卡号。" }
        return wireJson.decodeFromString(response.bodyAsText())
    }

    suspend fun change(id: String, card: String, version: String): DeviceView {
        val response = http.post("$origin/api/devices/$id/card") {
            contentType(ContentType.Application.Json)
            setBody(wireJson.encodeToString(CardChange(card, version)))
        }
        val body = response.bodyAsText()
        if (response.status.value != 200) {
            val message = runCatching { wireJson.decodeFromString<ApiError>(body).message }
                .getOrDefault("切换失败，请重新读取当前卡号后重试。")
            throw CardChangeFailure(message)
        }
        return wireJson.decodeFromString(body)
    }

    fun close() = http.close()
}

private data class Notice(val message: String, val success: Boolean)

private class CardChangeFailure(message: String) : Exception(message)

@Composable
private fun RemoteAimeApp() {
    val api = remember { RemoteApi() }
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<DeviceView>>(emptyList()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf<List<HistoryEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var historyLoading by remember { mutableStateOf(false) }
    var serverError by remember { mutableStateOf<String?>(null) }
    var historyError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<Notice?>(null) }
    val input = rememberTextFieldState()
    var busy by remember { mutableStateOf(false) }
    var writeGeneration by remember { mutableStateOf(0) }
    var refreshVersion by remember { mutableStateOf(0) }

    DisposableEffect(api) { onDispose { api.close() } }

    LaunchedEffect(input) {
        snapshotFlow { input.text.toString() }.collect {
            if (input.text.isNotEmpty()) notice = null
        }
    }

    LaunchedEffect(refreshVersion) {
        while (isActive) {
            val generation = writeGeneration
            val startedDuringWrite = busy
            try {
                val updated = api.devices()
                serverError = null
                if (!startedDuringWrite && !busy && generation == writeGeneration) {
                    devices = updated
                    if (devices.none { it.id == selectedId }) {
                        selectedId = devices.firstOrNull { it.online }?.id ?: devices.firstOrNull()?.id
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                serverError = "服务器暂时无法连接，正在自动重试。"
            } finally {
                loading = false
            }
            delay(2_000)
        }
    }

    LaunchedEffect(selectedId) {
        input.clearText()
        notice = null
        history = emptyList()
        historyError = null
        val id = selectedId ?: return@LaunchedEffect
        historyLoading = true
        while (isActive) {
            val generation = writeGeneration
            val startedDuringWrite = busy
            try {
                val updated = api.history(id)
                if (!startedDuringWrite && !busy && generation == writeGeneration) {
                    history = updated
                }
                historyError = null
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                historyError = "历史记录暂时无法同步，正在自动重试。"
            } finally {
                historyLoading = false
            }
            delay(2_000)
        }
    }

    val device = devices.firstOrNull { it.id == selectedId }
    val canWrite = device?.online == true && device.snapshot.version != null &&
        device.snapshot.status != FileStatus.UNREADABLE && serverError == null && !busy

    fun switchCard(card: String) {
        val target = device ?: return
        val version = target.snapshot.version ?: return
        if (!canWrite || !isValidCard(card)) return
        writeGeneration += 1
        busy = true
        notice = null
        scope.launch {
            try {
                val updated = api.change(target.id, card, version)
                devices = devices.map { if (it.id == updated.id) updated else it }
                input.clearText()
                notice = Notice("卡号已切换，客户端文件已确认写入。", true)
                try {
                    history = api.history(target.id)
                    historyError = null
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    historyError = "历史记录暂时无法同步，正在自动重试。"
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notice = Notice(
                    if (error is CardChangeFailure) error.message.orEmpty()
                    else "连接中断，请重新读取当前卡号后重试。",
                    false,
                )
            } finally {
                busy = false
                refreshVersion += 1
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Background)) {
        val compact = maxWidth < 820.dp
        val mobileViewportHeight = maxHeight.takeIf { compact }
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 14.dp else 36.dp, vertical = if (compact) 16.dp else 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 1_160.dp).fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = if (compact) 16.dp else 28.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("RemoteAime", fontSize = if (compact) 25.sp else 27.sp, fontWeight = FontWeight.Bold)
                        Text("卡号管理", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 3.dp))
                    }
                    TextButton(
                        onClick = { refreshVersion += 1 },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("刷新设备")
                    }
                }
                if (serverError != null) {
                    MessageBanner(serverError!!, false)
                    Spacer(Modifier.height(18.dp))
                }
                if (loading) {
                    LoadingPanel("正在读取设备")
                } else if (devices.isEmpty()) {
                    Panel {
                        Text("等待客户端连接", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "在目标文件夹启动客户端后，设备会自动出现在这里。",
                            color = Muted,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                } else if (compact) {
                    DevicePanel(devices, selectedId, true, !busy) { selectedId = it }
                    Spacer(Modifier.height(14.dp))
                    if (device != null) {
                        DeviceDetails(device, history, historyLoading, historyError, notice, input, busy, canWrite,
                            mobileViewportHeight = mobileViewportHeight, onSwitch = ::switchCard)
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Box(Modifier.width(250.dp)) {
                            DevicePanel(devices, selectedId, false, !busy) { selectedId = it }
                        }
                        Box(Modifier.weight(1f)) {
                            if (device != null) {
                                DeviceDetails(device, history, historyLoading, historyError, notice, input, busy, canWrite,
                                    mobileViewportHeight = null, onSwitch = ::switchCard)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DevicePanel(
    devices: List<DeviceView>,
    selectedId: String?,
    compact: Boolean,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    val currentDevice = devices.firstOrNull { it.id == selectedId }
    val collapsible = compact && currentDevice != null && devices.size > 1
    var expanded by remember(compact, selectedId) { mutableStateOf(false) }

    Panel(padding = if (compact) 12 else 16) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("设备", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text("${devices.count { it.online }} / ${devices.size} 在线", fontSize = 12.sp, color = Muted)
        }
        Spacer(Modifier.height(if (compact) 8.dp else 14.dp))
        if (collapsible && currentDevice != null) {
            DeviceItem(
                device = currentDevice,
                isSelected = true,
                enabled = enabled,
                actionLabel = if (expanded) "收起" else "切换设备",
            ) {
                expanded = !expanded
            }
        }
        if (!collapsible || expanded) {
            val choices = if (collapsible) devices.filterNot { it.id == selectedId } else devices
            val listModifier = if (collapsible) {
                Modifier.padding(top = 8.dp).heightIn(max = 248.dp).verticalScroll(rememberScrollState())
            } else {
                Modifier
            }
            Column(listModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.forEach { device ->
                    DeviceItem(device, device.id == selectedId, enabled && device.id != selectedId) {
                        expanded = false
                        onSelect(device.id)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceItem(
    device: DeviceView,
    isSelected: Boolean,
    enabled: Boolean,
    actionLabel: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(10.dp))
            .background(if (isSelected) PaleTeal else Color(0xFFF7F9FA))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { selected = isSelected }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusDot(device.online)
        Column(Modifier.weight(1f)) {
            Text(device.name, fontSize = 14.sp, color = if (isSelected) Teal else Ink,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (device.online) "已连接" else "离线", fontSize = 11.sp,
                color = Muted, modifier = Modifier.padding(top = 3.dp))
        }
        if (actionLabel != null) {
            Text(actionLabel, fontSize = 13.sp, color = if (enabled) Teal else Muted)
        }
    }
}

@Composable
private fun DeviceDetails(
    device: DeviceView,
    history: List<HistoryEntry>,
    historyLoading: Boolean,
    historyError: String?,
    notice: Notice?,
    input: TextFieldState,
    busy: Boolean,
    canWrite: Boolean,
    mobileViewportHeight: Dp?,
    onSwitch: (String) -> Unit,
) {
    val compact = mobileViewportHeight != null
    val panelPadding = if (compact) 14 else 24
    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 20.dp)) {
        Panel(padding = panelPadding) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text(device.name, modifier = Modifier.weight(1f), fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    StatusDot(device.online)
                    Text(if (device.online) "在线" else "离线", fontSize = 12.sp, color = Muted)
                }
            }
            if (!device.online) {
                Text("设备已离线，显示最后一次读取的卡号。", color = Amber, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 12.dp))
            }
            Column(Modifier.fillMaxWidth().padding(top = if (compact) 14.dp else 22.dp).clip(RoundedCornerShape(12.dp))
                .background(PaleTeal).padding(if (compact) 12.dp else 18.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (device.online) "当前卡号" else "上次读取的卡号", fontSize = 12.sp, color = Teal)
                    Text("aime.txt", fontSize = 12.sp, color = Teal)
                }
                val card = device.snapshot.card
                if (card != null) {
                    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 13.dp, bottom = 3.dp)) {
                        SelectionContainer {
                            Text(formatCard(card), fontFamily = FontFamily.Monospace,
                                fontSize = (maxWidth.value / 14.5f).coerceAtMost(29f).sp,
                                fontWeight = FontWeight.Medium, color = Ink, maxLines = 1)
                        }
                    }
                } else {
                    Text(fileStatusMessage(device.snapshot.status), fontSize = 16.sp,
                        fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 14.dp))
                }
            }
            if (device.online && device.snapshot.status == FileStatus.MISSING) {
                Text("写入新卡号后会创建 aime.txt。", color = Muted, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 12.dp))
            } else if (device.online && device.snapshot.status == FileStatus.INVALID) {
                Text("文件中的卡号格式有误，可以输入有效卡号进行替换。", color = Amber, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 12.dp))
            }
            Spacer(Modifier.height(if (compact) 16.dp else 24.dp))
            CardEditor(device, input, canWrite, busy, mobileViewportHeight, onSwitch)
            if (notice != null) {
                Spacer(Modifier.height(14.dp))
                MessageBanner(notice.message, notice.success)
            }
        }
        Panel(padding = panelPadding) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("历史卡号", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("${history.size} 个", fontSize = 12.sp, color = Muted)
            }
            if (historyError != null) {
                Text(historyError, color = Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
            }
            if (historyLoading) {
                Row(Modifier.padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("正在读取历史卡号", fontSize = 13.sp, color = Muted)
                }
            } else if (history.isEmpty()) {
                Text("读取或成功写入的卡号会保存在这里，方便快速切换。", color = Muted,
                    fontSize = 13.sp, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
            } else {
                Spacer(Modifier.height(12.dp))
                history.forEachIndexed { index, entry ->
                    if (index > 0) Divider(color = Line)
                    HistoryRow(entry, entry.card == device.snapshot.card, canWrite) { onSwitch(entry.card) }
                }
            }
        }
    }
}

@Composable
private fun CardEditor(
    device: DeviceView,
    input: TextFieldState,
    canWrite: Boolean,
    busy: Boolean,
    mobileViewportHeight: Dp?,
    onSwitch: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val editorRequester = remember { BringIntoViewRequester() }
    var inputFocused by remember { mutableStateOf(false) }
    // Keep pasted separators in the editor so normalizing them cannot move the caret.
    val card = normalizeInput(input.text.toString())
    val malformed = card.any { it !in '0'..'9' } || card.length > 20
    val alreadyCurrent = card.isNotEmpty() && card == device.snapshot.card
    val canSubmit = canWrite && isValidCard(card) && !alreadyCurrent

    LaunchedEffect(inputFocused, mobileViewportHeight) {
        if (inputFocused && mobileViewportHeight != null) editorRequester.bringIntoView()
    }

    fun submit() {
        val candidate = normalizeInput(input.text.toString())
        if (canWrite && isValidCard(candidate) && candidate != device.snapshot.card) {
            focusManager.clearFocus()
            onSwitch(candidate)
        }
    }

    Column(
        Modifier.fillMaxWidth().bringIntoViewRequester(editorRequester)
            .padding(bottom = if (mobileViewportHeight != null) 8.dp else 0.dp),
    ) {
        OutlinedTextField(
            state = input,
            modifier = Modifier.fillMaxWidth().onFocusChanged { inputFocused = it.isFocused },
            enabled = canWrite,
            textStyle = TextStyle(fontFamily = MaterialTheme.typography.body1.fontFamily, fontSize = 17.sp, color = Ink),
            label = { Text("卡号") },
            placeholder = { Text("输入或粘贴 20 位卡号", fontSize = 14.sp) },
            lineLimits = TextFieldLineLimits.SingleLine,
            isError = malformed,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            onKeyboardAction = { submit() },
            shape = RoundedCornerShape(10.dp),
            colors = TextFieldDefaults.outlinedTextFieldColors(
                focusedBorderColor = Teal, unfocusedBorderColor = Line,
                disabledBorderColor = Line, backgroundColor = Color.White,
            ),
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(when {
                malformed -> "卡号只能包含 20 位数字"
                alreadyCurrent -> "此卡号正在使用"
                !device.online -> "设备重新连接后可切换"
                device.snapshot.status == FileStatus.UNREADABLE -> "请先检查客户端的文件读取权限"
                else -> "保留前导零"
            }, modifier = Modifier.weight(1f).padding(end = 8.dp), fontSize = 11.sp, color = if (malformed) Red else Muted)
            Text("${card.length} / 20", fontSize = 11.sp, color = Muted)
        }
        Button(
            onClick = ::submit,
            enabled = canSubmit,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 48.dp),
            shape = RoundedCornerShape(10.dp),
            elevation = ButtonDefaults.elevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Muted)
                Spacer(Modifier.width(8.dp))
            }
            Text(if (busy) "正在写入…" else "写入卡号", fontSize = 14.sp)
        }
    }
}

@Composable
private fun HistoryRow(entry: HistoryEntry, current: Boolean, enabled: Boolean, onSwitch: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Text(formatCard(entry.card), fontSize = (maxWidth.value / 14.5f).coerceAtMost(14f).sp,
                        fontFamily = FontFamily.Monospace, maxLines = 1)
                }
            }
            Text(relativeTime(entry.lastUsedAt), fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 5.dp))
        }
        if (current) {
            Text("当前使用", fontSize = 11.sp, color = Teal, modifier = Modifier.padding(start = 8.dp))
        } else {
            TextButton(
                onClick = onSwitch,
                enabled = enabled,
                modifier = Modifier.widthIn(min = 56.dp).heightIn(min = 48.dp)
                    .semantics { contentDescription = "切换到卡号 ${formatCard(entry.card)}" },
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text("切换", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun Panel(padding: Int = 24, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), elevation = 0.dp,
        border = BorderStroke(1.dp, Line), backgroundColor = Color.White) {
        Column(Modifier.padding(padding.dp)) { content() }
    }
}

@Composable
private fun MessageBanner(message: String, success: Boolean) {
    Text(message, color = if (success) Teal else Red, fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (success) PaleTeal else Color(0xFFFBEFF0)).padding(12.dp))
}

@Composable
private fun LoadingPanel(message: String) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(message, color = Muted, fontSize = 14.sp)
        }
    }
}

@Composable
private fun StatusDot(online: Boolean) {
    Box(Modifier.size(7.dp).clip(CircleShape).background(if (online) Color(0xFF429C77) else Color(0xFFADB6BC)))
}

private fun normalizeInput(value: String): String = value.filterNot { it == ' ' || it == '\t' || it == '\r' || it == '\n' }

private fun formatCard(card: String): String = card.chunked(5).joinToString(" ")

private fun fileStatusMessage(status: FileStatus): String = when (status) {
    FileStatus.MISSING -> "尚未创建卡号文件"
    FileStatus.INVALID -> "文件中的卡号格式有误"
    FileStatus.UNREADABLE -> "无法读取卡号文件"
    FileStatus.READY -> "等待客户端读取"
}

private fun relativeTime(timestamp: Long): String {
    val minutes = ((Clock.System.now().toEpochMilliseconds() - timestamp).coerceAtLeast(0) / 60_000)
    return when {
        minutes < 1 -> "刚刚使用"
        minutes < 60 -> "${minutes} 分钟前使用"
        minutes < 1_440 -> "${minutes / 60} 小时前使用"
        else -> "${minutes / 1_440} 天前使用"
    }
}
