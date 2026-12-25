// SPDX-License-Identifier: Apache-2.0
package io.github.guanzi008.k10companion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.f0c.k10bleplus.ble.BleConnectionState
import io.github.f0c.k10bleplus.ble.K10BleManager
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val ORIGIN = "https://appassets.androidplatform.net"
private const val HOME_PAGE = "$ORIGIN/assets/index.html"

class MainActivity : ComponentActivity() {
    private lateinit var radio: K10BleManager
    private lateinit var web: WebView
    private var session: String? = null
    private var connectId = 0
    private var picker: android.app.AlertDialog? = null
    private var chosenFile: ValueCallback<Array<Uri>>? = null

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
        radio = K10BleManager(applicationContext).also { it.setAutoReconnect(false) }
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        web = WebView(this)
        val container = FrameLayout(this)
        container.setBackgroundColor(0xff162624.toInt())
        container.addView(web, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        web.settings.javaScriptEnabled = true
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
                        if (connectId != 0) emit(JSONObject().put("id", connectId))
                        connectId = 0
                    }
                    is BleConnectionState.Error -> fail("蓝牙连接失败 · ${link.message}")
                    BleConnectionState.Idle -> if (session != null && connectId == 0) fail("蓝牙连接已断开")
                    else -> Unit
                }
            }
        }
        radio.onUartBytes = { value ->
            runOnUiThread { emit(JSONObject().put("data", Base64.encodeToString(value, Base64.NO_WRAP))) }
        }
        radio.onDisconnected = { runOnUiThread { if (session != null) fail("蓝牙连接已断开") } }
        web.loadUrl(HOME_PAGE)
    }

    private fun handle(message: JSONObject) {
        val action = message.optString("action")
        val token = message.optString("session")
        val id = message.optInt("id")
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

    private fun scan() {
        if (session == null) return
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("选择 K10 Pro")
            .setItems(arrayOf("正在扫描附近的手台…"), null)
            .setNegativeButton("取消") { _, _ -> fail("已取消连接") }
            .setOnCancelListener { fail("已取消连接") }
            .create()
        picker = dialog
        dialog.show()
        radio.startScan()
        updatePicker()
    }

    private fun updatePicker() {
        val dialog = picker ?: return
        val devices = radio.discoveredDevices.value
        val list = dialog.listView
        val labels = devices.map { it.name + "  ·  " + it.address }
        val scanning = radio.state.value is BleConnectionState.Scanning
        list.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1,
            labels.ifEmpty { listOf(if (scanning) "正在扫描附近的手台…" else "未发现手台，点此重新扫描") })
        list.setOnItemClickListener { _, _, position, _ ->
            val device = devices.getOrNull(position)
            if (device == null) {
                if (!scanning) radio.startScan()
                return@setOnItemClickListener
            }
            picker = null
            dialog.dismiss()
            radio.connect(device.address)
        }
    }

    private fun emit(detail: JSONObject) {
        val token = session ?: return
        detail.put("session", token)
        web.evaluateJavascript("dispatchEvent(new CustomEvent('k10-ble',{detail:JSON.parse(${JSONObject.quote(detail.toString())})}))", null)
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
        picker?.dismiss()
        picker = null
        runCatching { radio.disconnect() }
    }

    override fun onDestroy() {
        chosenFile?.onReceiveValue(null)
        end()
        runCatching { radio.close() }
        web.destroy()
        super.onDestroy()
    }
}
