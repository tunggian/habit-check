package app.habitcheck.android

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private const val backupFormat = "habitcheck-backup"
private const val backupVersion = 1
private const val maxBackupBytes = 16 * 1024 * 1024

internal fun encodeBackup(records: List<Record>): String =
    JSONObject().put("format", backupFormat).put("version", backupVersion)
        .put("records", encodeRecords(records)).toString()

internal fun decodeBackup(raw: String): List<Record> {
    val document = JSONObject(raw)
    require(document.getString("format") == backupFormat)
    require(document.getInt("version") == backupVersion)
    val records = decodeRecords(document.getJSONArray("records"))
    require(records.mapTo(HashSet(), Record::key).size == records.size)
    return records
}

private class BackupTooLarge : IOException()

private fun readBackup(resolver: ContentResolver, uri: Uri): List<Record> {
    val raw = resolver.openInputStream(uri)?.use { source ->
        val buffer = ByteArray(8192)
        val bytes = ByteArrayOutputStream()
        while (true) {
            val count = source.read(buffer)
            if (count == -1) break
            if (bytes.size() + count > maxBackupBytes) throw BackupTooLarge()
            bytes.write(buffer, 0, count)
        }
        bytes.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF")
    } ?: throw IOException()
    return decodeBackup(raw)
}

private fun writeBackup(resolver: ContentResolver, uri: Uri, records: List<Record>) {
    val bytes = encodeBackup(records).toByteArray(Charsets.UTF_8)
    if (bytes.size > maxBackupBytes) throw BackupTooLarge()
    resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IOException()
}

@Composable
internal fun LocalBackupSettings(app: HabitApplication) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<List<Record>?>(null) }

    fun run(operation: String, action: suspend () -> Unit) {
        busy = true
        message = null
        failed = false
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failed = true
                message = when {
                    error is BackupTooLarge -> "备份超过 16 MB，无法$operation。"
                    operation == "导入" && error is IOException -> "无法读取备份文件。"
                    operation == "导入" -> "备份格式不正确或版本不受支持。"
                    operation == "合并" -> "无法合并备份，请重试。"
                    else -> "无法保存备份文件，请选择可写的位置。"
                }
            } finally {
                busy = false
            }
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) run("导出") {
            withContext(Dispatchers.IO) { writeBackup(app.contentResolver, uri, app.repository.outgoing()) }
            message = "备份已导出。"
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) run("导入") {
            pending = withContext(Dispatchers.IO) { readBackup(app.contentResolver, uri) }
        }
    }
    AppCard {
        Text("本地备份", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("将习惯、分类和打卡记录保存为文件。导入时与本机记录合并。",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                export.launch("HabitCheck-$stamp.json")
            }) { Text("导出备份") }
            OutlinedButton(enabled = !busy, onClick = { importLauncher.launch(arrayOf("*/*")) }) { Text("导入备份") }
        }
        val status = if (busy) "正在处理备份…" else message
        status?.let {
            Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }

    pending?.let { records ->
        val habits = records.count { it.key.startsWith("habit/") }
        val checks = records.count { it.key.startsWith("check/") && it.value == "true" }
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("合并本地备份？") },
            text = { Text("备份中有 $habits 项习惯和 $checks 条完成记录。同一条记录发生冲突时，保留较新的版本。") },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } },
            confirmButton = {
                Button(onClick = {
                    pending = null
                    run("合并") {
                        val changed = app.repository.importBackup(records)
                        message = if (changed) "备份已合并。" else "备份中没有更新的记录。"
                        if (changed) {
                            try {
                                HabitWidget().updateWidgets(app)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                Log.w("LocalBackup", "Widget refresh failed after import", error)
                            }
                        }
                    }
                }) { Text("合并备份") }
            }
        )
    }
}
