// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.webkit.*
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import io.github.f0c.k10bleplus.BuildConfig
import io.github.f0c.k10bleplus.ble.InstallerPort
import io.github.f0c.k10bleplus.store.RadioViewModel
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.*
import org.json.JSONObject

private const val ORIGIN="https://appassets.androidplatform.net/"
private val tabs=setOf("slots","fw","updates")
internal class InstallerUi {
    var busy by mutableStateOf(false)
    var linked by mutableStateOf(false)
    var isWorkbench=false
    var ready by mutableStateOf(false)
    var view: WebView? = null
    var port by mutableStateOf<InstallerPort?>(null)
    var nextId=0
    fun script(js:String) { view?.evaluateJavascript(js,null) }
    fun connect(on:Boolean) = script("window.slotConnection?.($on)")
    fun back() = script("window.installerBack?.()")
    fun detach(vm:RadioViewModel,handoff:Boolean=false){
        val id=port?.id ?: return
        val old=checkNotNull(port)
        if(handoff && !old.boot && old.port!=null && vm.ble.resumeAfterSlots(old.port)){
            old.stopped=true
            port=null
            isWorkbench=false
            linked=false
        }else release(vm)
        script("window.serialLost?.("+id+")")
    }
    fun release(vm:RadioViewModel) {
        val target=port ?: return
        port=null
        isWorkbench=false
        linked=false
        target.stopped=true
        if(target.shared) vm.ble.leaveSlots() else vm.ble.releaseInstaller(checkNotNull(target.port))
    }
}

private fun WebView.attachInstaller(bridge: InstallerBridge) {
    addJavascriptInterface(bridge, "K10Installer")
}

private class InstallerBridge(
    private val vm: RadioViewModel, private val ui: InstallerUi,
    private val scope: CoroutineScope, val navigate:(String)->Unit,
    val openUrl:(String)->Unit, val saveFile:(String,ByteArray)->Unit
) {
    @JavascriptInterface fun version()=BuildConfig.VERSION_NAME
    @JavascriptInterface fun busy(value:Boolean) { scope.launch { ui.busy=value;ui.view?.keepScreenOn=value } }
    @JavascriptInterface fun link(active:Boolean,workbench:Boolean) { scope.launch { ui.linked=active; ui.isWorkbench=active && workbench } }
    @JavascriptInterface fun log(text:String) { vm.appendLog(text.take(180)) }
    @JavascriptInterface fun external(url:String) { scope.launch { openUrl(url) } }
    @JavascriptInterface fun save(name:String,encoded:String) {
        if(encoded.length>6_000_000)return
        val bytes=runCatching { Base64.decode(encoded,Base64.DEFAULT) }.getOrNull() ?: return
        scope.launch { saveFile(name.substringAfterLast('/').take(120),bytes) }
    }
    @JavascriptInterface fun action(name:String) {
        scope.launch {
            when (name) {
                "syncResources" -> if (!ui.busy && !ui.linked && ui.port==null) {
                    ui.ready=false
                    log("正在同步固件和应用")
                    ui.view?.reload()
                }
                "ready" -> ui.ready=true
                "slots","fw","mirror" -> if(!ui.busy)navigate(name)
                "check" -> {
                    val text=withContext(Dispatchers.IO) {
                        runCatching {
                            val conn=URL("https://api.github.com/repos/guanzi008/k10pro-nor-companion/releases/latest")
                                .openConnection() as HttpURLConnection
                            conn.connectTimeout=8000
                            conn.readTimeout=8000
                            try {
                                val tag=JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).getString("tag_name")
                                val remote=tag.removePrefix("v").split(".").map { it.toInt() }
                                val local=version().split(".").map { it.toInt() }
                                val newer=remote.zip(local).firstOrNull{it.first!=it.second}?.let{it.first>it.second} ?: false
                                if(newer)"最新发布 $tag" else "已是最新版本"
                            } finally { conn.disconnect() }
                        }.getOrDefault("检查失败，请稍后重试或打开发布页。")
                    }
                    ui.script("window.updateStatus("+JSONObject.quote(text)+")")
                    log(text)
                }
            }
        }
    }
    @JavascriptInterface fun io(request:Int, op:String, session:Int, payload:String) {
        scope.launch {
            fun reply(error:String?,value:String?) {
                ui.script("window.k10Reply($request,"+
                    (error?.let(JSONObject::quote)?:"null")+","+(value?.let(JSONObject::quote)?:"null")+")")
            }
            try {
                val result=when(op){
                    "open","boot" -> {
                        check(ui.port==null && !vm.isBusy.value){"请等待当前操作完成"}
                        check(!vm.offlinePass.value && !vm.audio.wanted.value && vm.shortwave.value?.active!=true &&
                            !vm.tracker.tracking.value && vm.tracker.capture.value==null){"请先停止收音、短波和卫星跟踪"}
                        vm.mirror.stopAndJoin()
                        val port=if(op=="open" && vm.ble.isUsb){
                            vm.ble.shareSlots(++ui.nextId)
                        }else{
                            val device=vm.ble.claimInstaller()
                            if(vm.ble.installerPort!==device)error("USB 已断开")
                            InstallerPort(++ui.nextId,device,op=="boot")
                        }
                        ui.port=port
                        log(if(port.boot)"USB 固件升级接口已打开" else "USB 插件接口已打开")
                        port.id.toString()
                    }
                    "close" -> {
                        if(ui.port?.id==session)ui.release(vm)
                        null
                    }
                    else -> {
                        val target=ui.port
                        check(target!=null && target.id==session){"USB 已断开"}
                        when(op){
                            "read" -> Base64.encodeToString(target.read(),Base64.NO_WRAP)
                            "write" -> {
                                require(payload.length<=512)
                                target.write(Base64.decode(payload,Base64.DEFAULT))
                                null
                            }
                            else -> error("未知操作")
                        }
                    }
                }
                reply(null,result)
            } catch (e:CancellationException) {throw e}
            catch(e:Exception) {
                val message=e.message ?: "USB 通信失败"
                log(message)
                reply(message,null)
            }
        }
    }
}

// Only the two JSON endpoints are accessible from the installer. HTML,
// scripts and the JavaScript bridge always stay on the local asset origin.
private val distributionPath = Regex("/distribution(?:/[a-f0-9]{64})?\\.json")
private fun assetResponse(activity:Activity,request:WebResourceRequest): WebResourceResponse? {
    val url=request.url
    if (!request.isForMainFrame && request.method=="GET" && url.scheme=="https" &&
        url.encodedAuthority=="k10.mm.md" && distributionPath.matches(url.encodedPath.orEmpty())) return null
    val blocked=WebResourceResponse("text/plain","UTF-8",404,"Missing",emptyMap(),ByteArrayInputStream(byteArrayOf()))
    if(!url.toString().startsWith(ORIGIN))return blocked
    val path=url.path?.removePrefix("/") ?: return blocked
    if(path.isBlank() || ".." in path || '\\' in path)return blocked
    val type=when(path.substringAfterLast('.')){
        "html" -> "text/html"
        "js","mjs" -> "application/javascript"
        "json" -> "application/json"
        "css" -> "text/css"
        "svg" -> "image/svg+xml"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "png" -> "image/png"
        "mp4" -> "video/mp4"
        else -> "application/octet-stream"
    }
    val source=runCatching { activity.assets.open("installer/$path") }.getOrNull() ?: return blocked
    val policy="default-src 'self'; connect-src 'self' blob: https://k10.mm.md; img-src 'self' blob:; style-src 'self' 'unsafe-inline'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"
    return WebResourceResponse(type,if(type.startsWith("text")||type.contains("javascript"))"UTF-8" else null,
        200,"OK",mapOf("Content-Security-Policy" to policy,"Cache-Control" to "no-store"),source)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun InstallerView(vm:RadioViewModel,ui:InstallerUi,tab:String,modifier:Modifier,navigate:(String)->Unit) {
    val activity=LocalContext.current as Activity
    val scope=rememberCoroutineScope()
    val route by rememberUpdatedState(navigate)
    var chooser by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var export by remember { mutableStateOf<ByteArray?>(null) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        chooser?.onReceiveValue(uri?.let {arrayOf(it)})
        chooser=null
    }
    val saver=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val data=export
        export=null
        if(uri!=null && data!=null)scope.launch {
            val ok=withContext(Dispatchers.IO) {
                runCatching { checkNotNull(activity.contentResolver.openOutputStream(uri)).use { it.write(data) } }.isSuccess
            }
            Toast.makeText(activity,if(ok)"文件已保存" else "保存失败",Toast.LENGTH_SHORT).show()
        }
    }
    val bridge: InstallerBridge = remember {
        InstallerBridge(vm,ui,scope,{route(it)},{url->
            if(url.startsWith("https://"))runCatching {activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
                .onFailure {vm.appendLog("请安装浏览器后打开链接")}
        },{name,data-> if(export==null){ export=data;saver.launch(name) }})
    }
    DisposableEffect(ui) {
        vm.ble.installerLost={
            ui.port?.let { old->
                old.stopped=true
                ui.port=null
                ui.linked=false
                ui.script("window.serialLost?.("+old.id+")")
            }
        }
        onDispose {
            chooser?.onReceiveValue(null)
            ui.release(vm)
            vm.ble.installerLost=null
            ui.view?.apply {removeJavascriptInterface("K10Installer");stopLoading();destroy()}
            ui.view=null
            ui.linked=false
            ui.isWorkbench=false
            ui.ready=false
            ui.busy=false
        }
    }
    val dark=DarkUi
    val background=MaterialTheme.colorScheme.background.toArgb()
    val mode=if(dark)"dark" else "light"
    val currentMode by rememberUpdatedState(mode)
    // Update the existing document without reloading the installer or USB bridge.
    fun applyMode(view:WebView){
        view.evaluateJavascript("document.documentElement.dataset.theme='$currentMode'",null)
    }
    AndroidView(modifier=modifier,factory={context->
        WebView(context).apply {
            setBackgroundColor(background)
            settings.apply {
                javaScriptEnabled=true
                domStorageEnabled=true
                allowFileAccess=false
                allowContentAccess=false
                mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode=WebSettings.LOAD_NO_CACHE
            }
            webViewClient=object:WebViewClient(){
                override fun onPageFinished(view:WebView,url:String){ applyMode(view) }
                override fun shouldInterceptRequest(v:WebView,r:WebResourceRequest)=assetResponse(activity,r)
                override fun shouldOverrideUrlLoading(v:WebView,r:WebResourceRequest)=true
            }
            webChromeClient=object:WebChromeClient(){
                override fun onShowFileChooser(v:WebView,cb:ValueCallback<Array<Uri>>,params:FileChooserParams):Boolean{
                    chooser?.onReceiveValue(null)
                    chooser=cb
                    picker.launch(arrayOf("*/*"))
                    return true
                }
                override fun onConsoleMessage(m:ConsoleMessage):Boolean {
                    if(m.messageLevel()==ConsoleMessage.MessageLevel.ERROR)vm.appendLog("安装器 · "+m.message().take(160))
                    return true
                }
            }
            attachInstaller(bridge)
            ui.view=this
            loadUrl(ORIGIN+"index.html?edition=workbench&tab="+tab+"&theme="+mode)
        }
    },update={ view->
        view.setBackgroundColor(background)
        if(view.tag!=mode){
            view.tag=mode
            applyMode(view)
        }
    })
    LaunchedEffect(tab,ui.ready) {
        if(ui.ready && tab in tabs)ui.script("window.showTab?.('$tab')")
    }
}
