// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.ui

import android.view.ViewTreeObserver
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import io.github.f0c.k10bleplus.audio.WiredMic
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.f0c.k10bleplus.protocol.Mirror
import io.github.f0c.k10bleplus.store.RadioViewModel
import kotlin.math.round

private val keypad = listOf(
    listOf("A/B" to 10, "V/M" to 11, "BAND" to 16, "侧键 3" to 25),
    listOf("MENU" to 17, "◀" to 12, "▶" to 13, "EXIT" to 18),
    listOf("1" to 1, "2" to 2, "3" to 3, "＊" to 14),
    listOf("4" to 4, "5" to 5, "6" to 6, "0" to 0),
    listOf("7" to 7, "8" to 8, "9" to 9, "#" to 15),
    listOf("侧键 1" to 24, "侧键 2" to 23, "PTT · 按住讲话" to Mirror.PTT)
)

@Composable
fun MirrorScreen(vm: RadioViewModel, back: () -> Unit) {
    val remote = vm.mirror
    val status by remote.display.collectAsState()
    val link by vm.ble.state.collectAsState()
    val ready by vm.liveReady.collectAsState()
    val busy by vm.isBusy.collectAsState()
    val sw by vm.shortwave.collectAsState()
    val normalAudio by vm.audio.wanted.collectAsState()
    val sheet by vm.showBleSheet.collectAsState()
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val context = LocalContext.current
    val mic = remember { WiredMic(context.applicationContext) }
    var useMic by remember { mutableStateOf(false) }
    var micError by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        useMic = granted && mic.available()!=null
        if (!useMic) micError="需要麦克风权限和独立音频适配线"
    }
    fun stopVoice() { mic.close(); remote.talk(false) }
    var resumed by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var retry by remember { mutableIntStateOf(0) }
    BackHandler { back() }
    DisposableEffect(owner,view) {
        val listener = LifecycleEventObserver { _, event ->
            if (event==Lifecycle.Event.ON_RESUME) resumed=true
            if (event==Lifecycle.Event.ON_PAUSE) { stopVoice(); remote.exit(); resumed=false }
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) stopVoice() }
        owner.lifecycle.addObserver(listener)
        view.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        onDispose {
            mic.close()
            owner.lifecycle.removeObserver(listener)
            view.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
        }
    }
    val block = when {
        !link.isConnected -> "请先连接手台"
        !ready -> "等待工作台固件返回实时状态"
        busy || sw?.active==true || normalAudio || vm.ble.lastStockStatus?.control!=0 ->
            "请先结束电台收音、调频、短波或设置读写"
        else -> null
    }
    val enabled = block == null && resumed && !sheet
    DisposableEffect(enabled,link,retry) {
        val release = if (enabled) remote.enter() else null
        onDispose { release?.invoke() }
    }
    val live = enabled && status.screen!=null
    LaunchedEffect(live,status.talking) {
        if (!live) {mic.close();useMic=false}
        mic.transmit(live && status.talking)
    }
    LaunchedEffect(status.releaseId) {
        if (status.releaseId > 0) mic.close()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=14.dp),
        horizontalAlignment=Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=back) { Text("‹ 电台") }
            Text("镜像",fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleLarge,
                modifier=Modifier.weight(1f).padding(start=8.dp))
            TextButton(onClick={vm.setShowBleSheet(true)}) {
                Text(if (!link.isConnected) "连接" else if (link.isUsb) "USB" else "蓝牙")
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().widthIn(max=780.dp)) {
            val wide = maxWidth >= 590.dp
            val screen: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally) {
                    Box(Modifier.widthIn(max=352.dp).fillMaxWidth()
                        .background(Color(0xff22352e),RoundedCornerShape(12.dp)).padding(9.dp)) {
                        Canvas(Modifier.fillMaxWidth().aspectRatio(2f)
                            .background(Color(0xffd6e1bc)).semantics {contentDescription="手台实时屏幕"}) {
                            if (live) status.screen?.let { image ->
                                val dx=size.width/128
                                val dy=size.height/64
                                for (y in 0..63) for (x in 0..127) {
                                    if (image[y/8*128+x].toInt() and (1 shl (y%8)) == 0) continue
                                    val left=round(x*dx)
                                    val top=round(y*dy)
                                    drawRect(Color(0xff122f24),Offset(left,top),
                                        Size(round((x+1)*dx)-left,round((y+1)*dy)-top))
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("手机收听",fontWeight=FontWeight.SemiBold)
                        Text(if(status.listening && live) "手台静音" else "开启后手台静音",
                            Modifier.weight(1f).padding(horizontal=8.dp),style=MaterialTheme.typography.bodySmall)
                        Switch(status.listening && live,{micError="";remote.listen(it)},
                            enabled=live && !status.switching && !status.talking && !useMic)
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("手机麦克风",fontWeight=FontWeight.SemiBold)
                        Text("需接手台音频适配线",Modifier.weight(1f).padding(horizontal=8.dp),
                            style=MaterialTheme.typography.bodySmall)
                        Switch(useMic,{ value ->
                            micError=""
                            if (!value) {stopVoice();useMic=false}
                            else if (mic.available()==null) micError="请连接专用音频适配线，USB 数据线不能传送话音"
                            else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
                                useMic=true
                            else permission.launch(Manifest.permission.RECORD_AUDIO)
                        },enabled=live && !status.listening && !status.talking && !status.switching)
                    }
                    val message = if (useMic) status.note.replace("手台麦克风","手机麦克风") else status.note
                    Text(block ?: micError.ifEmpty {message},style=MaterialTheme.typography.bodyMedium,
                        color=if(status.talking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (enabled && status.failed) TextButton(onClick={retry++}) {Text("重新读屏")}
                    if (normalAudio) TextButton(onClick={vm.toggleAudioStream(false)}) {Text("结束电台收音")}
                }
            }
            val buttons: @Composable () -> Unit = {
                Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    keypad.forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            row.forEach { (label,code) ->
                                val ptt = code == Mirror.PTT
                                val available = live && (!ptt || status.canTalk)
                                var down by remember { mutableStateOf(false) }
                                val color = when {
                                    ptt && status.talking -> Color(0xffb83124)
                                    ptt -> Color(0xff984510)
                                    down -> Color(0xff24694c)
                                    else -> Color(0xff263f37)
                                }
                                Box(Modifier.weight(if(ptt)2.08f else 1f)
                                    .defaultMinSize(minHeight=46.dp)
                                    .background(color.copy(alpha=if(available)1f else .46f),RoundedCornerShape(10.dp))
                                    .semantics {
                                        role=Role.Button
                                        if(!available) disabled()
                                        else if(!ptt) {
                                            onClick {remote.key(code,false);true}
                                            onLongClick {remote.key(code,true);true}
                                        }
                                    }
                                    .pointerInput(available,code,useMic) {
                                        if (available) detectTapGestures(onPress = {
                                            val start=android.os.SystemClock.elapsedRealtime()
                                            down=true
                                            try {
                                                if (ptt) {
                                                    micError=""
                                                    if (useMic) mic.start(ready = {
                                                        if (down) remote.talk(true)
                                                    }) { error ->
                                                        stopVoice(); useMic=false; micError=error
                                                    } else remote.talk(true)
                                                }
                                                if (tryAwaitRelease() && !ptt)
                                                    remote.key(code,android.os.SystemClock.elapsedRealtime()-start>=900)
                                            } catch(e: IllegalStateException) {
                                                micError=e.message ?: "麦克风不可用"
                                            } finally { if(ptt) stopVoice(); down=false }
                                        })
                                    }.padding(horizontal=2.dp,vertical=8.dp),contentAlignment=Alignment.Center) {
                                    Text(if(ptt && status.talking)"发射中" else label,
                                        color=Color.White,style=MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }
            if (wide) Row(horizontalArrangement=Arrangement.spacedBy(18.dp)){
                Box(Modifier.weight(1f)){screen()}
                Box(Modifier.weight(1.15f)){buttons()}
            } else Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                screen()
                buttons()
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
