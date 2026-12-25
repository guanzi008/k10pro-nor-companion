// SPDX-License-Identifier: Apache-2.0
package io.github.guanzi008.k10companion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.app.AlertDialog
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ListView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import io.github.f0c.k10bleplus.ble.BleConnectionState
import io.github.f0c.k10bleplus.ble.K10BleManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private const val ORIGIN = "https://appassets.androidplatform.net"
private const val HOME_PAGE = "$ORIGIN/assets/index.html"

class MainActivity : ComponentActivity() {
    private lateinit var radio: K10BleManager
    private lateinit var web: WebView
    private lateinit var mediaFiles: MediaFiles
    private var receiverAudio: ReceiveAudio? = null
    private var session: String? = null
    private var connectId = 0
    private var picker: AlertDialog? = null
    private var pickerList: ListView? = null
    private var chosenFile: ValueCallback<Array<Uri>>? = null
    private val deviceTimeout = android.os.Handler(android.os.Looper.getMainLooper())
    private val connectionExpired = Runnable {
        if (connectId != 0 && picker == null) fail("蓝牙连接超时，请重新选择手台")
    }
    private var orbitRequest: Job? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (session != null && connectId != 0) {
            if (result.values.all { it }) scan() else fail("请在系统设置中允许蓝牙权限")
        }
    }

    private val documentPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        chosenFile?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
        chosenFile = null
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        radio = K10BleManager(applicationContext)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        web = WebView(this)
        WebView.setWebContentsDebuggingEnabled((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        mediaFiles = MediaFiles(this, lifecycleScope) { emitEvent("k10-media", it) }
        val container = FrameLayout(this)
        container.setBackgroundColor(0xff162624.toInt())
        container.addView(web, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                return loader.shouldInterceptRequest(request.url)
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.scheme == "https" && url.host == "appassets.androidplatform.net" && url.path == "/assets/index.html") return false
                if (url.scheme == "https" && request.isForMainFrame) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
                }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, result: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                chosenFile?.onReceiveValue(null)
                chosenFile = result
                return try { documentPicker.launch(params.createIntent()); true }
                catch (_: android.content.ActivityNotFoundException) { chosenFile = null; false }
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(web, "k10Android", setOf(ORIGIN)) { _, message, _, main, _ ->
                if (main) message.data?.let { runCatching { handle(JSONObject(it)) } }
            }
        }
        setContentView(container)
        ViewCompat.requestApplyInsets(container)
        lifecycleScope.launch { radio.discoveredDevices.collect { updatePicker() } }
        lifecycleScope.launch {
            radio.state.collect { link ->
                when (link) {
                    is BleConnectionState.Connected -> {
                        deviceTimeout.removeCallbacks(connectionExpired)
                        if (connectId != 0) emit(JSONObject().put("id", connectId))
                        connectId = 0
                    }
                    is BleConnectionState.Error -> fail("蓝牙连接失败 · ${link.message}")
                    BleConnectionState.Idle, BleConnectionState.Scanning -> updatePicker()
                    else -> Unit
                }
            }
        }
        radio.onUartBytes = { value ->
            emit(JSONObject().put("data", Base64.encodeToString(value, Base64.NO_WRAP)))
        }
        web.loadUrl(HOME_PAGE)
    }

    private fun handle(message: JSONObject) {
        val action = message.optString("action")
        val token = message.optString("session")
        val id = message.optInt("id")
        if (action.startsWith("file-")) {
            mediaFiles.handle(action, message)
            return
        }
        if (action == "orbit-fetch") {
            requestOrbit(message.optLong("id"), message.optInt("catalog"))
            return
        }
        if (!token.matches(Regex("[A-Za-z0-9-]{1,64}"))) return
        when (action) {
            "connect" -> if (id > 0 && session == null) {
                session = token
                connectId = id
                val requested = if (Build.VERSION.SDK_INT >= 31) {
                    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                } else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
                val missing = requested.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                if (missing.isEmpty()) scan() else permissions.launch(missing.toTypedArray())
            }
            "disconnect" -> if (session == token) end()
            "audio-setup", "audio-options", "audio-pcm", "audio-clear", "audio-priority" -> {
                if (session == token && connectId == 0) audioCommand(action, message, token)
            }
            "write" -> if (session == token && id > 0 && connectId == 0) {
                val encoded = message.optString("data")
                val data = runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull()
                if (data == null || data.size !in 12..199) {
                    emit(JSONObject().put("id", id).put("error", "蓝牙请求长度不符"))
                    return
                }
                lifecycleScope.launch {
                    val result = runCatching { radio.writeCompanion(data) }
                    if (session == token) {
                        val reply = JSONObject().put("id", id)
                        result.exceptionOrNull()?.let { reply.put("error", "写入蓝牙失败 · ${it.message}") }
                        emit(reply)
                    }
                }
            }
        }
    }

    private fun requestOrbit(id: Long, catalog: Int) {
        if (id <= 0 || catalog !in 1..999_999_999) return
        orbitRequest?.cancel()
        orbitRequest = lifecycleScope.launch {
            val response = JSONObject().put("id", id)
            try {
                val body = withContext(Dispatchers.IO) {
                    val link = URL("https://celestrak.org/NORAD/elements/gp.php?CATNR=$catalog&FORMAT=JSON")
                        .openConnection() as HttpURLConnection
                    try {
                        link.instanceFollowRedirects = false
                        link.connectTimeout = 5000
                        link.readTimeout = 5000
                        check(link.responseCode == 200)
                        val bytes = link.inputStream.use { stream ->
                            val buffer = ByteArray(24001)
                            var size = 0
                            while (size < buffer.size) {
                                val count = stream.read(buffer, size, buffer.size - size)
                                if (count < 0) break
                                size += count
                            }
                            check(size in 1..24000)
                            String(buffer, 0, size, Charsets.UTF_8)
                        }
                        bytes
                    } finally { link.disconnect() }
                }
                response.put("orbit", body)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                response.put("error", "无法获取 CelesTrak 轨道数据")
            }
            emitEvent("k10-orbit", response)
        }
    }

    private fun audioCommand(action: String, message: JSONObject, token: String) {
        when (action) {
            "audio-setup" -> {
                receiverAudio?.close()
                receiverAudio = if (message.optBoolean("enabled")) ReceiveAudio { data ->
                    if (session == token) emitEvent("k10-media", data)
                } else null
                receiverAudio?.configure(message.optBoolean("play"), message.optBoolean("sstv"))
            }
            "audio-options" -> receiverAudio?.configure(message.optBoolean("play"), message.optBoolean("sstv"))
            "audio-clear" -> receiverAudio?.clear()
            "audio-priority" -> radio.audioPriority(message.optBoolean("high"))
            "audio-pcm" -> {
                val data = message.optString("data")
                if (data.length == 856) {
                    val bytes = runCatching { Base64.decode(data, Base64.NO_WRAP) }.getOrNull() ?: return
                    receiverAudio?.enqueue(bytes, message.optBoolean("gap"))
                }
            }
        }
    }

    private fun scan() {
        if (session == null) return
        val list = ListView(this).apply {
            minimumHeight = (100 * resources.displayMetrics.density).toInt()
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("选择 K10 Pro")
            .setView(list)
            .setNegativeButton("取消") { _, _ -> fail("已取消连接") }
            .setNeutralButton("重新扫描", null)
            .setOnCancelListener { fail("已取消连接") }
            .create()
        picker = dialog
        pickerList = list
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { radio.startScan() }
        radio.startScan()
        updatePicker()
    }

    private fun updatePicker() {
        val dialog = picker ?: return
        val list = pickerList ?: return
        val devices = radio.discoveredDevices.value
        val labels = devices.map { it.name + "  ·  " + it.address }
        val scanning = radio.state.value is BleConnectionState.Scanning
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = !scanning
        list.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1,
            labels.ifEmpty { listOf(if (scanning) "正在扫描附近的手台…" else "未发现手台") })
        list.setOnItemClickListener { _, _, position, _ ->
            val device = devices.getOrNull(position) ?: return@setOnItemClickListener
            picker = null
            pickerList = null
            dialog.dismiss()
            radio.connect(device.address)
            deviceTimeout.postDelayed(connectionExpired, 10000)
        }
    }

    private fun emit(detail: JSONObject) {
        val token = session ?: return
        detail.put("session", token)
        emitEvent("k10-ble", detail)
    }

    private fun emitEvent(name: String, detail: JSONObject) {
        web.evaluateJavascript("dispatchEvent(new CustomEvent(${JSONObject.quote(name)},{detail:JSON.parse(${JSONObject.quote(detail.toString())})}))", null)
    }

    private fun fail(message: String) {
        if (session == null) return
        val detail = JSONObject().put("error", message)
        if (connectId != 0) detail.put("id", connectId) else detail.put("disconnected", true)
        emit(detail)
        end()
    }

    private fun end() {
        session = null
        connectId = 0
        deviceTimeout.removeCallbacks(connectionExpired)
        receiverAudio?.close()
        receiverAudio = null
        picker?.dismiss()
        picker = null
        pickerList = null
        runCatching { radio.disconnect() }
    }

    override fun onDestroy() {
        chosenFile?.onReceiveValue(null)
        orbitRequest?.cancel()
        mediaFiles.close()
        end()
        runCatching { radio.close() }
        web.destroy()
        super.onDestroy()
    }

    override fun onPause() {
        web.evaluateJavascript("dispatchEvent(new Event('k10-background'))", null)
        super.onPause()
    }
}
