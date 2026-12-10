package app.habitcheck.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private val syncSuccess = Color(0xFF155B32) to Color(0xFFE2F4E8)
private val syncPending = Color(0xFF6E4300) to Color(0xFFFFEFC5)
private val syncFailed = Color(0xFF98261E) to Color(0xFFFFE8E5)
private val syncSuccessDark = Color(0xFFAAEDBC) to Color(0xFF173D29)
private val syncPendingDark = Color(0xFFFFDB89) to Color(0xFF493514)
private val syncFailedDark = Color(0xFFFFB6AD) to Color(0xFF512724)

internal fun SyncStatus.label(): String = when {
    address.isBlank() -> "尚未连接"
    !enabled -> "自动同步已暂停"
    phase == SyncPhase.RUNNING -> "正在同步"
    phase == SyncPhase.WAITING -> "等待同步"
    phase == SyncPhase.RETRYING -> "等待重试"
    phase == SyncPhase.FAILED -> "同步失败"
    else -> "已同步"
}

@Composable
internal fun WebDavSettings(app: HabitApplication) {
    val settings = app.settings
    val status = settings.status.collectAsState().value
    val enabled = status.enabled
    val address = status.address
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<DavConfig?>(null) }
    var confirmPause by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun run(action: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                error = syncError(exception)
            } finally {
                busy = false
            }
        }
    }

    AppCard {
        Text("云端备份", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        val dark = isSystemInDarkTheme()
        val colors = when {
            enabled && status.phase == SyncPhase.FAILED -> if (dark) syncFailedDark else syncFailed
            enabled && status.phase == SyncPhase.READY -> if (dark) syncSuccessDark else syncSuccess
            else -> if (dark) syncPendingDark else syncPending
        }
        SyncBadge(status.label(), colors, status.phase == SyncPhase.RUNNING || busy)
        if (address.isBlank()) {
            Text("连接你的 WebDAV 后，打卡记录会自动同步到 HabitCheck 文件夹。",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(address, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val last = if (status.lastSuccess > 0) {
                remember(status.lastSuccess) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(status.lastSuccess)) }
            } else "尚未完成"
            Text("上次成功同步 · $last", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        (error ?: status.error?.takeIf { enabled })?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        if (address.isBlank()) {
            Button(onClick = { editing = DavConfig("", "", "") }, enabled = !busy) { Text("连接 WebDAV") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        if (enabled) SyncWork.runNow(app) else run {
                            withContext(Dispatchers.IO) {
                                editSyncSettings {
                                    val config = settings.config()
                                    WebDav(config).probe()
                                    settings.save(config)
                                }
                            }
                            SyncWork.start(app)
                        }
                    },
                    enabled = !busy && status.phase != SyncPhase.RUNNING
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (enabled) "立即同步" else "继续同步")
                }
                OutlinedButton(onClick = {
                    run {
                        editing = withContext(Dispatchers.IO) {
                            runCatching { settings.config() }
                                .getOrElse { DavConfig(settings.address, settings.username, "") }
                        }
                    }
                }, enabled = !busy) { Text("编辑连接") }
            }
            if (enabled) TextButton(onClick = { confirmPause = true }, enabled = !busy) { Text("暂停自动同步") }
        }
    }

    editing?.let { initial ->
        DavConnectionDialog(initial, onClose = { editing = null }, onSave = { config ->
            withContext(Dispatchers.IO) {
                editSyncSettings {
                    WebDav(config).probe()
                    settings.save(config)
                }
            }
            editing = null
            error = null
            SyncWork.start(app)
        })
    }
    if (confirmPause) {
        AlertDialog(
            onDismissRequest = { confirmPause = false },
            title = { Text("暂停自动同步？") },
            text = { Text("打卡记录会继续保存在手机上。你可以随时使用原连接继续同步。") },
            dismissButton = { TextButton(onClick = { confirmPause = false }) { Text("取消") } },
            confirmButton = {
                TextButton(onClick = {
                    confirmPause = false
                    run {
                        withContext(Dispatchers.IO) { editSyncSettings { settings.disable() } }
                        SyncWork.cancel(app)
                    }
                }) { Text("暂停同步") }
            }
        )
    }
}

@Composable
private fun SyncBadge(label: String, colors: Pair<Color, Color>, busy: Boolean) {
    Surface(
        color = colors.second, contentColor = colors.first, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) CircularProgressIndicator(Modifier.size(13.dp), color = colors.first, strokeWidth = 2.dp)
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun DavConnectionDialog(
    initial: DavConfig,
    onClose: () -> Unit,
    onSave: suspend (DavConfig) -> Unit
) {
    var address by remember { mutableStateOf(initial.address) }
    var username by remember { mutableStateOf(initial.username) }
    var password by remember { mutableStateOf(initial.password) }
    var reveal by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var tested by remember { mutableStateOf<DavConfig?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmHttp by remember { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val config = DavConfig(address.trim(), username.trim(), password)
    val dark = isSystemInDarkTheme()

    fun connect(save: Boolean) {
        busy = true
        error = null
        tested = null
        scope.launch {
            try {
                if (save) onSave(config) else {
                    withContext(Dispatchers.IO) { WebDav(config).testConnection() }
                    tested = config
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                error = syncError(exception)
            } finally {
                busy = false
            }
        }
    }

    fun submit(save: Boolean) {
        focus.clearFocus()
        if (config.address.startsWith("http://", ignoreCase = true)) confirmHttp = save else connect(save)
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (initial.address.isBlank()) "连接 WebDAV" else "编辑 WebDAV 连接") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    address, { address = it; error = null }, label = { Text("服务器地址") },
                    placeholder = { Text("https://example.com/dav/") }, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(), singleLine = true
                )
                OutlinedTextField(
                    username, { username = it; error = null }, label = { Text("用户名") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy
                )
                OutlinedTextField(
                    password, { password = it; error = null }, label = { Text("密码") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { TextButton(onClick = { reveal = !reveal }, enabled = !busy) {
                        Text(if (reveal) "隐藏" else "显示")
                    } }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { submit(false) }, enabled = !busy && address.isNotBlank()) { Text("测试连接") }
                    if (busy) CircularProgressIndicator(
                        Modifier.size(18.dp), color = (if (dark) syncPendingDark else syncPending).first, strokeWidth = 2.dp
                    )
                }
                if (tested == config) {
                    Text("连接成功。保存后会验证写入权限并开始同步。",
                        color = (if (dark) syncSuccessDark else syncSuccess).first,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("取消") } },
        confirmButton = { Button(onClick = { submit(true) }, enabled = !busy && address.isNotBlank()) {
            Text("保存并同步")
        } }
    )

    confirmHttp?.let { save ->
        AlertDialog(
            onDismissRequest = { confirmHttp = null },
            title = { Text("使用局域网 HTTP？") },
            text = { Text("HTTP 会以明文传输密码和打卡记录，请仅在可信局域网使用。") },
            dismissButton = { TextButton(onClick = { confirmHttp = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = { confirmHttp = null; connect(save) }) { Text("继续连接") } }
        )
    }
}
