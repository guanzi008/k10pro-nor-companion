// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.ui

import android.view.ViewTreeObserver
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import io.github.f0c.k10bleplus.audio.WiredMic
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import java.util.Locale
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
    listOf("A/B" to 10, "V/M" to 11, "BAND" to 16),
    listOf("MENU" to 17, "◀" to 12, "▶" to 13, "EXIT" to 18),
    listOf("1" to 1, "2" to 2, "3" to 3, "＊" to 14),
    listOf("4" to 4, "5" to 5, "6" to 6, "0" to 0),
    listOf("7" to 7, "8" to 8, "9" to 9, "#" to 15)
)
private val sideKeys=listOf("PTT" to Mirror.PTT,"侧键 1" to 24,"侧键 2" to 23,"侧键 3" to 25)

@Composable
private fun PanelCard(content:@Composable ColumnScope.()->Unit) {
    val shape=RoundedCornerShape(13.dp)
    Column(Modifier.fillMaxWidth().background(Panel,shape).border(1.dp,Outline,shape).padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
}

@Composable
fun MirrorScreen(vm: RadioViewModel, radio: () -> Unit, audio: () -> Unit, sstv: () -> Unit) {
    var inverse by rememberSaveable { mutableStateOf(false) }
    var rate by rememberSaveable { mutableIntStateOf(vm.mirror.frameRate) }
    var frozen by remember { mutableStateOf<ByteArray?>(null) }
    val saver=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")){uri->
        val data=frozen
        if(uri!=null && data!=null) {
            runCatching {
                val image=android.graphics.Bitmap.createBitmap(128,64,android.graphics.Bitmap.Config.ARGB_8888)
                for(y in 0..63)for(x in 0..127){
                    val lit=data[y/8*128+x].toInt() and (1 shl (y%8))!=0
                    image.setPixel(x,y,if(lit!=inverse)0xffcde5ff.toInt() else 0xff080c11.toInt())
                }
                checkNotNull(vm.getApplication<android.app.Application>().contentResolver.openOutputStream(uri)).use {
                    check(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                }
            }.onSuccess {vm.appendLog("已保存镜像 PNG")}.onFailure {vm.appendLog("镜像保存失败")}
        }
        frozen=null
    }
    val remote = vm.mirror
    val status by remote.display.collectAsState()
    var paused by remember { mutableStateOf(false) }
    var meters by remember { mutableStateOf(remote.sampleMeters) }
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
        paused=false
        remote.paused=false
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
    val tile: @Composable (String,Int,Modifier)->Unit={label,code,modifier->
        val ptt=code==Mirror.PTT
        val available=live && !paused && (!ptt || status.canTalk)
        var down by remember {mutableStateOf(false)}
        val shape=RoundedCornerShape(9.dp)
        val fill=when{
            ptt && status.talking->Color(0xffb83832)
            down->Color(0xff275fa8)
            ptt->Color(0xff1b436d)
            code==25->Color(0xff203a54)
            else->Color(0xff1b232e)
        }
        Box(modifier.clip(shape).background(fill).border(1.dp,if(ptt)Color(0xff3572ad) else Outline,shape)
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
            }.padding(horizontal=1.dp),contentAlignment=Alignment.Center) {
            Text(if(ptt && status.talking)"发射中" else label,
                color=if(available || ptt)Ink else Color(0xffa5b4c7),fontSize=if(code in 0..9)16.sp else 12.sp,
                fontWeight=if(ptt || code in 0..9)FontWeight.SemiBold else FontWeight.Medium,maxLines=1)
        }
    }
    val compact=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<480
    val screen:@Composable ()->Unit={
        PanelCard {
            val config = androidx.compose.ui.platform.LocalConfiguration.current
            val narrow = (if (compact) config.screenWidthDp / 2 else config.screenWidthDp) / config.fontScale < 372
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.SpaceBetween) {
                if (!narrow) Text("手台屏幕 128×64",fontWeight=FontWeight.SemiBold,color=Color(0xffafc2d9),fontSize=14.sp)
                if (compact) Text("连接",Modifier.clickable {vm.setShowBleSheet(true)}.padding(5.dp),color=Accent,fontSize=12.sp)
                Text("实时电台",Modifier.clickable(onClick=radio).padding(5.dp),color=Accent,fontSize=12.sp)
                Text("收音",Modifier.clickable(onClick=audio).padding(5.dp),color=Accent,fontSize=12.sp)
                Text("SSTV",Modifier.clip(RoundedCornerShape(6.dp)).background(Outline)
                    .clickable(role=Role.Button,onClick=sstv).padding(horizontal=9.dp,vertical=5.dp),
                    color=Accent,fontWeight=FontWeight.SemiBold,fontSize=13.sp)
            }
            val bright=Color(0xffcde5ff)
            val dark=Color(0xff080c11)
            Box(Modifier.fillMaxWidth().aspectRatio(2f).clip(RoundedCornerShape(8.dp))
                .background(if(inverse)bright else dark).border(1.dp,Outline,RoundedCornerShape(8.dp)),
                contentAlignment=Alignment.Center) {
                Canvas(Modifier.fillMaxSize().semantics {contentDescription="手台实时屏幕"}) {
                    if(live)status.screen?.let { image->
                        val dx=size.width/128
                        val dy=size.height/64
                        for(y in 0..63)for(x in 0..127) {
                            if(image[y/8*128+x].toInt() and (1 shl (y%8))==0)continue
                            val left=round(x*dx)
                            val top=round(y*dy)
                            drawRect(if(inverse)dark else bright,Offset(left,top),
                                Size(round((x+1)*dx)-left,round((y+1)*dy)-top))
                        }
                    }
                }
                if(!live)Text(block ?: status.note,Modifier.padding(15.dp),
                    color=if(inverse)dark else Muted,fontSize=13.sp)
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Row(Modifier.clickable {inverse=!inverse},verticalAlignment=Alignment.CenterVertically){
                    Checkbox(inverse,null,Modifier.size(22.dp))
                    Text(" 反色",fontSize=13.sp,color=Muted)
                }
                Spacer(Modifier.weight(1f))
                Text(if(!live)"等待连接" else if(paused)"已暂停" else String.format(Locale.US,"%d ms · %.1f 帧/秒",status.frameMs,status.fps),
                    fontSize=12.sp,color=Muted)
                Spacer(Modifier.width(10.dp))
                Text("存 PNG",Modifier.clickable(enabled=live && !status.talking){
                    frozen=status.screen?.copyOf()
                    saver.launch("K10-"+System.currentTimeMillis()+".png")
                }.padding(vertical=4.dp),color=if(live)Accent else Muted,fontSize=12.sp)
            }
            if(enabled && status.failed)CompactButton("重新读屏"){retry++}
        }
    }
    val keyboard:@Composable ()->Unit={
        PanelCard {
            Text("虚拟按键",fontWeight=FontWeight.SemiBold,color=Color(0xffafc2d9),fontSize=14.sp)
            Row(Modifier.fillMaxWidth().height(if(compact)219.dp else 241.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Column(Modifier.weight(.82f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    sideKeys.forEach { (label,code)->tile(label,code,
                        Modifier.fillMaxWidth().weight(if(code==Mirror.PTT)2.1f else 1f)) }
                }
                Column(Modifier.weight(4f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    keypad.forEach { row->
                        Row(Modifier.weight(1f).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            row.forEach { (label,code)->tile(label,code,Modifier.weight(1f).fillMaxHeight()) }
                        }
                    }
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)){
        BoxWithConstraints(Modifier.fillMaxWidth()){
            if(maxWidth>=570.dp)Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Box(Modifier.weight(1f)){screen()}
                Box(Modifier.weight(1f)){keyboard()}
            }else Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                screen()
                keyboard()
            }
        }
        PanelCard{
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                CompactButton(if(paused)"继续看屏" else "暂停看屏",live && !status.talking && !status.listening){
                    paused=!paused;remote.paused=paused
                }
                CompactButton("抓一帧",live && !status.talking){remote.snapshot()}
                CompactButton("采集电量与信号",primary=meters){meters=!meters;remote.sampleMeters=meters}
            }
            if(meters && live) {
                val volts=status.voltage?.let {String.format(Locale.US,"%.2f V",it/100.0)} ?: "--"
                val strength=status.signal?.let {"$it dBm"} ?: "--"
                Text(if(status.talking || status.listening || paused)"电量和信号采样暂停" else "电池 $volts    信号 $strength",
                    fontSize=13.sp,color=Muted)
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
                Text("刷新率",fontSize=13.sp,color=Muted)
                for(n in listOf(1,2,4,8))CompactButton("$n 帧",primary=rate==n){
                    rate=n
                    remote.frameRate=n
                }
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("手机收听",fontWeight=FontWeight.SemiBold)
                Text(if(status.listening && live) "手台静音" else "开启后手台静音",
                    Modifier.weight(1f).padding(horizontal=8.dp),style=MaterialTheme.typography.bodySmall)
                Switch(status.listening && live,{micError="";remote.listen(it)},
                    enabled=live && !paused && !status.switching && !status.talking && !useMic)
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
                },enabled=live && !paused && !status.listening && !status.talking && !status.switching)
            }
            val message = if (useMic) status.note.replace("手台麦克风","手机麦克风") else status.note
            Text(block ?: micError.ifEmpty {message},style=MaterialTheme.typography.bodyMedium,
                color=if(status.talking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            if (normalAudio) TextButton(onClick={vm.toggleAudioStream(false)}) {Text("结束电台收音")}

        }
    }
}
