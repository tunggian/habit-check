package app.habitcheck.android

import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Xml
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.KeyStore
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class DavConfig(val address: String, val username: String, val password: String)

enum class SyncPhase { IDLE, WAITING, RUNNING, READY, RETRYING, FAILED }
data class SyncStatus(
    val phase: SyncPhase,
    val lastSuccess: Long,
    val error: String?,
    val enabled: Boolean,
    val address: String
)

class SyncSettings(context: Context) {
    private val prefs = context.getSharedPreferences("webdav", Context.MODE_PRIVATE)
    private val statusValue = MutableStateFlow(readStatus())
    val status = statusValue.asStateFlow()
    val enabled get() = prefs.getBoolean("enabled", false)
    val address get() = prefs.getString("address", "").orEmpty()
    val username get() = prefs.getString("username", "").orEmpty()
    val revision get() = prefs.getLong("revision", 0)

    val deviceId: String = prefs.getString("device", null) ?: UUID.randomUUID().toString().also {
        check(prefs.edit().putString("device", it).commit())
    }

    fun config(): DavConfig {
        val secret = prefs.getString("secret", "").orEmpty()
        val password = if (secret.isEmpty()) "" else {
            val (iv, data) = secret.split(':', limit = 2).map { Base64.decode(it, Base64.NO_WRAP) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            cipher.doFinal(data).decodeToString()
        }
        return DavConfig(prefs.getString("address", "").orEmpty(), prefs.getString("username", "").orEmpty(), password)
    }

    fun save(config: DavConfig) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val secret = listOf(cipher.iv, cipher.doFinal(config.password.encodeToByteArray()))
            .joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) }
        val previousAddress = address
        val previousUsername = prefs.getString("username", "").orEmpty()
        check(prefs.edit().putString("address", config.address)
            .putString("username", config.username).putString("secret", secret)
            .putBoolean("enabled", true).apply {
                if (previousAddress != config.address || previousUsername != config.username) remove("lastSuccess")
            }.commit())
        waitForSync()
    }

    fun disable() {
        check(prefs.edit().putBoolean("enabled", false).commit())
        report(SyncPhase.IDLE)
    }

    @Synchronized
    fun markPending() {
        prefs.edit().putLong("revision", revision + 1).apply()
        if (enabled && statusValue.value.phase != SyncPhase.RUNNING) waitForSync()
    }

    internal fun waitForSync() = report(SyncPhase.WAITING)
    internal fun started() = report(SyncPhase.RUNNING)
    internal fun failure(message: String, retrying: Boolean) =
        report(if (retrying) SyncPhase.RETRYING else SyncPhase.FAILED, message)

    @Synchronized
    fun succeeded(coveredRevision: Long) {
        prefs.edit().putLong("lastSuccess", System.currentTimeMillis()).apply()
        report(if (revision == coveredRevision) SyncPhase.READY else SyncPhase.WAITING)
    }

    @Synchronized
    private fun report(phase: SyncPhase, error: String? = null) {
        prefs.edit().putString("phase", phase.name).putString("syncError", error).apply()
        statusValue.value = SyncStatus(phase, prefs.getLong("lastSuccess", 0), error, enabled, address)
    }

    private fun readStatus(): SyncStatus {
        val saved = prefs.getString("phase", null)?.let { name -> SyncPhase.entries.firstOrNull { it.name == name } }
        val phase = when {
            !enabled -> SyncPhase.IDLE
            saved == null || saved == SyncPhase.RUNNING || saved == SyncPhase.IDLE -> SyncPhase.WAITING
            else -> saved
        }
        return SyncStatus(phase, prefs.getLong("lastSuccess", 0), prefs.getString("syncError", null), enabled, address)
    }

    @Synchronized
    private fun key(): SecretKey {
        val alias = "habitcheck-webdav"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
}

class DavException(message: String, val retryable: Boolean = false, val statusCode: Int? = null) : IOException(message)

private val devicePattern = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
private val recordFile = Regex("(${devicePattern.pattern})\\.json")
private val jsonType = "application/json; charset=utf-8".toMediaType()
private val xmlType = "application/xml; charset=utf-8".toMediaType()
data class DavDirectory(val devices: List<String>, val hasLegacyFolder: Boolean)

private fun isLan(address: InetAddress): Boolean {
    val bytes = address.address
    return address.isLoopbackAddress || address.isSiteLocalAddress ||
        (bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc)
}

class WebDav(private val config: DavConfig, transport: OkHttpClient = OkHttpClient()) {
    private val base = config.address.trim().toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null }
        ?: throw DavException("请输入有效的 WebDAV 地址")
    private val basePath = base.encodedPath.trimEnd('/')
    private val addressIsFolder = base.pathSegments.lastOrNull { it.isNotEmpty() } == "HabitCheck"
    private val folder = base.newBuilder().encodedPath(
        if (addressIsFolder) "$basePath/" else "$basePath/HabitCheck/"
    ).build()
    private val parent = base.newBuilder().encodedPath(
        if (addressIsFolder) basePath.substringBeforeLast('/') + "/" else "$basePath/"
    ).build()
    private val client = transport.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .proxy(java.net.Proxy.NO_PROXY)
        .callTimeout(20, TimeUnit.SECONDS)
        .apply {
            if (!base.isHttps) dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return Dns.SYSTEM.lookup(hostname).filter(::isLan).ifEmpty {
                        throw DavException("明文 HTTP 仅可连接局域网地址，请使用 HTTPS。")
                    }
                }
            })
        }
        .build()

    fun testConnection() {
        val target = if (addressIsFolder) folder else parent
        try {
            propfind(target, "0") {}
        } catch (error: DavException) {
            if (!addressIsFolder || error.statusCode != 404) throw error
            propfind(parent, "0") {}
        }
    }

    fun probe() {
        ensureFolder()
        val path = folder.newBuilder().addPathSegment(".probe-${UUID.randomUUID()}.json").build()
        request(path, "PUT", "{}".toRequestBody(jsonType)).use { validate(it.code) }
        request(path, "DELETE").use { if (it.code != 404) validate(it.code) }
    }

    fun ensureFolder() {
        try {
            propfind(folder, "0") {}
            return
        } catch (error: DavException) {
            if (error.statusCode != 404) throw error
        }
        request(folder, "MKCOL").use { response ->
            if (response.code != 405) validate(response.code)
        }
        propfind(folder, "0") {}
    }

    fun directory(): DavDirectory = directory(folder)

    private fun directory(target: HttpUrl): DavDirectory {
        val ids = sortedSetOf<String>()
        var legacy = false
        propfind(target, "1") { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.depth == 3 &&
                    parser.name == "href" && parser.namespace == "DAV:") {
                    val member = target.resolve(parser.nextText().trim()) ?: continue
                    if (member.scheme == target.scheme && member.host == target.host && member.port == target.port &&
                        member.encodedPath.trimEnd('/').substringBeforeLast('/') + "/" == target.encodedPath) {
                        val name = member.pathSegments.lastOrNull { it.isNotEmpty() }.orEmpty()
                        if (name == "HabitCheck") legacy = true
                        if (!member.encodedPath.endsWith('/')) {
                            recordFile.matchEntire(name)?.groupValues?.get(1)?.let(ids::add)
                        }
                    }
                }
            }
        }
        return DavDirectory(ids.toList(), legacy)
    }

    private fun propfind(target: HttpUrl, depth: String, parse: (XmlPullParser) -> Unit) {
        val body = """<?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>
        """.trimIndent().toRequestBody(xmlType)
        request(target, "PROPFIND", body, depth).use { response ->
            validate(response.code)
            if (response.code != 207) throw DavException("服务器没有返回 WebDAV 目录列表")
            val payload = response.body ?: throw DavException("服务器返回了空目录响应", true)
            val parser = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                setInput(payload.byteStream(), null)
            }
            try {
                if (parser.nextTag() != XmlPullParser.START_TAG ||
                    parser.name != "multistatus" || parser.namespace != "DAV:") {
                    throw DavException("地址返回的内容不是 WebDAV 目录")
                }
                parse(parser)
            } catch (_: org.xmlpull.v1.XmlPullParserException) {
                throw DavException("服务器返回的 WebDAV 目录格式有误")
            }
        }
    }

    fun download(id: String): List<Record> = download(id, folder)

    private fun download(id: String, target: HttpUrl): List<Record> {
        request(target.newBuilder().addPathSegment("$id.json").build(), "GET").use { response ->
            if (response.code == 404) return emptyList()
            validate(response.code)
            val payload = response.body ?: throw DavException("云端同步文件为空", true)
            return decode(payload.string())
        }
    }

    fun legacyRecords(): List<Record> {
        val legacy = folder.newBuilder().addPathSegment("HabitCheck").addPathSegment("").build()
        val devices = try {
            directory(legacy).devices
        } catch (error: DavException) {
            if (error.statusCode == 404) return emptyList()
            throw error
        }
        return devices.flatMap { download(it, legacy) }
    }

    fun upload(id: String, records: List<Record>) {
        request(file(id), "PUT", encode(records).toRequestBody(jsonType)).use { validate(it.code) }
    }

    private fun file(id: String) = folder.newBuilder().addPathSegment("$id.json").build()

    private fun execute(url: HttpUrl, method: String, body: RequestBody?, depth: String?) =
        client.newCall(Request.Builder().url(url).method(method, body).apply {
            if (config.username.isNotEmpty() || config.password.isNotEmpty()) {
                header("Authorization", Credentials.basic(config.username, config.password, Charsets.UTF_8))
            }
            if (depth != null) header("Depth", depth)
        }.build()).execute()

    private fun request(url: HttpUrl, method: String, body: RequestBody? = null, depth: String? = null): okhttp3.Response {
        val response = execute(url, method, body, depth)
        val redirected = response.header("Location")?.let(url::resolve)
        if (response.code in setOf(301, 307, 308) && redirected != null && redirected != url &&
            redirected.scheme == url.scheme && redirected.host == url.host && redirected.port == url.port &&
            redirected.username.isEmpty() && redirected.password.isEmpty() &&
            redirected.query == null && redirected.fragment == null &&
            redirected.encodedPath.trimEnd('/') == url.encodedPath.trimEnd('/')) {
            response.close()
            return execute(redirected, method, body, depth)
        }
        return response
    }

    private fun validate(code: Int) {
        if (code in 200..299) return
        throw when (code) {
            401 -> DavException("验证失败（401）。请检查用户名、密码或应用专用密码。", statusCode = code)
            403 -> DavException("没有目录权限（403）。请检查账户的读取、写入权限。", statusCode = code)
            405, 501 -> DavException("该地址不支持所需的 WebDAV 操作（$code）。请检查 WebDAV 入口。", statusCode = code)
            in 300..399 -> DavException("服务器要求重定向，请填写最终 WebDAV 地址")
            404, 409 -> DavException("找不到 WebDAV 目录（$code）。请检查地址。", statusCode = code)
            507 -> DavException("WebDAV 存储空间不足（507）。", statusCode = code)
            else -> DavException("WebDAV 请求失败（$code）。", code >= 500 || code == 408 || code == 429, code)
        }
    }
}

internal fun encodeRecords(records: List<Record>): JSONArray {
    val array = JSONArray()
    records.forEach { record ->
        array.put(JSONObject().put("key", record.key).put("value", record.value)
            .put("version", record.version).put("author", record.author))
    }
    return array
}

private fun encode(records: List<Record>) =
    JSONObject().put("schema", 1).put("records", encodeRecords(records)).toString()

internal fun decodeRecords(records: JSONArray): List<Record> = List(records.length()) { index ->
    val item = records.getJSONObject(index)
    val record = Record(item.getString("key"), item.getString("value"),
        item.getLong("version"), item.getString("author"))
    validateRecord(record)
    record
}

private fun decode(text: String): List<Record> {
    try {
        val document = JSONObject(text)
        if (document.getInt("schema") != 1) throw DavException("云端数据版本不受支持")
        return decodeRecords(document.getJSONArray("records"))
    } catch (error: DavException) {
        throw error
    } catch (_: Exception) {
        throw DavException("云端同步文件格式有误")
    }
}

private fun validateRecord(record: Record) {
    require(record.version in 1..<(Long.MAX_VALUE - 1))
    require(devicePattern.matches(record.author))
    val parts = record.key.split('/')
    require(parts.size >= 2 && devicePattern.matches(parts[1]))
    when (parts[0]) {
        "check" -> {
            require(parts.size == 3 && record.value in setOf("true", "false"))
            LocalDate.parse(parts[2])
        }
        "habit" -> {
            require(parts.size == 2)
            val habit = Habit.from(record)
            require(habit.name.isNotBlank() && (habit.categoryId == null || devicePattern.matches(habit.categoryId)))
        }
        "category" -> require(parts.size == 2)
        else -> error("Unknown record")
    }
}

object SyncWork {
    // Local WebDAV may be reachable on Wi-Fi without Android's public internet validation.
    private val network = Constraints.Builder().setRequiredNetworkRequest(
        NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED).build(),
        NetworkType.NOT_REQUIRED
    ).build()

    fun enqueue(context: Context) {
        if (!(context.applicationContext as HabitApplication).settings.enabled) return
        val request = OneTimeWorkRequestBuilder<DavWorker>().setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniqueWork("habit-dav-immediate", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun start(context: Context) {
        val work = PeriodicWorkRequestBuilder<DavWorker>(15, TimeUnit.MINUTES).setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("habit-dav-periodic", ExistingPeriodicWorkPolicy.UPDATE, work)
        enqueue(context)
    }

    fun runNow(context: Context) {
        val app = context.applicationContext as HabitApplication
        if (!app.settings.enabled) return
        WorkManager.getInstance(context).enqueueUniqueWork(
            "habit-dav-manual", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<DavWorker>().setInputData(workDataOf("manual" to true)).build()
        )
    }

    fun cancel(context: Context) {
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork("habit-dav-immediate")
        manager.cancelUniqueWork("habit-dav-periodic")
        manager.cancelUniqueWork("habit-dav-manual")
    }
}

private val syncLock = Mutex()
internal suspend fun <T> editSyncSettings(update: suspend () -> T): T = syncLock.withLock { update() }

suspend fun WebDav.synchronize(
    repository: HabitRepository,
    isCurrent: () -> Boolean = { true }
): Boolean = withContext(Dispatchers.IO) {
    val deviceId = repository.deviceId
    val directory = try {
        directory()
    } catch (error: DavException) {
        if (error.statusCode != 404) throw error
        ensureFolder()
        directory()
    }
    val snapshots = directory.devices.associateWith(::download)
    val legacy = if (directory.hasLegacyFolder) legacyRecords() else emptyList()
    if (!isCurrent()) return@withContext false
    val changed = repository.merge(snapshots.values.flatten() + legacy)
    val outgoing = repository.outgoing()
    if (outgoing != snapshots[deviceId].orEmpty().sortedBy(Record::key) && isCurrent()) {
        upload(deviceId, outgoing)
    }
    changed
}

class DavWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = syncLock.withLock {
        val app = applicationContext as HabitApplication
        val settings = app.settings
        if (!settings.enabled) return@withLock Result.success()
        val revision = settings.revision
        settings.started()
        try {
            val config = settings.config()
            val dav = withContext(Dispatchers.IO) { WebDav(config) }
            val changed = dav.synchronize(app.repository) {
                settings.enabled && settings.config() == config
            }
            if (settings.enabled) settings.succeeded(revision)
            if (changed) HabitWidget().updateWidgets(app)
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val retry = (error as? DavException)?.retryable
                ?: (error is IOException && error !is javax.net.ssl.SSLException)
            val retrying = retry && !inputData.getBoolean("manual", false) && runAttemptCount < 4
            if (settings.enabled) settings.failure(syncError(error), retrying)
            if (retrying) Result.retry() else Result.success()
        }
    }
}

fun syncError(error: Exception): String = when (error) {
    is DavException -> error.message ?: "同步失败"
    is javax.net.ssl.SSLException -> tlsError(error)
    is UnknownHostException -> "无法解析服务器地址。请检查域名或网络。"
    is java.net.SocketTimeoutException -> "连接服务器超时。请检查服务是否在线。"
    is IOException -> "无法连接 WebDAV。请检查手机网络或服务器状态。"
    else -> "无法读取或保存 WebDAV 设置"
}

private fun tlsError(error: javax.net.ssl.SSLException): String {
    val causes = generateSequence<Throwable>(error) { it.cause?.takeUnless { next -> next === it } }.take(12).toList()
    val validation = causes.filterIsInstance<java.security.cert.CertPathValidatorException>().firstOrNull()
    return when {
        causes.any { it is java.security.cert.CertificateExpiredException } ||
            validation?.reason == java.security.cert.CertPathValidatorException.BasicReason.EXPIRED ->
            "HTTPS 证书已过期。请检查手机日期，或更新服务器证书。"
        causes.any { it is java.security.cert.CertificateNotYetValidException } ||
            validation?.reason == java.security.cert.CertPathValidatorException.BasicReason.NOT_YET_VALID ->
            "HTTPS 证书尚未生效。请检查手机日期和证书生效时间。"
        causes.any {
            it is javax.net.ssl.SSLPeerUnverifiedException &&
                it.message.orEmpty().contains("hostname", ignoreCase = true)
        } -> "HTTPS 证书与服务器地址不匹配。请使用证书上列出的域名。"
        validation != null || causes.any { it is java.security.cert.CertificateException ||
            it is javax.net.ssl.SSLPeerUnverifiedException } ->
            "Android 无法信任此 HTTPS 证书。请在服务器上安装受信任的证书并配置完整证书链（fullchain）。"
        else -> "HTTPS 握手失败。请检查服务器的 TLS 配置和证书链。"
    }
}

