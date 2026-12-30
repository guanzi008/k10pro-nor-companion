package io.github.f0c.k10bleplus.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.f0c.k10bleplus.BuildConfig
import io.github.f0c.k10bleplus.ble.BleConnectionState
import io.github.f0c.k10bleplus.sat.SatellitePass
import io.github.f0c.k10bleplus.sat.SatelliteTracker
import io.github.f0c.k10bleplus.store.RadioViewModel

internal val Ink:Color @Composable get() = MaterialTheme.colorScheme.onSurface
internal val Muted:Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val Accent:Color @Composable get() = MaterialTheme.colorScheme.primary
internal val Outline:Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
internal val Panel:Color @Composable get() = MaterialTheme.colorScheme.surface
internal val DarkUi:Boolean @Composable get() = io.github.f0c.k10bleplus.ui.theme.LocalDark.current
private val Nav:Color @Composable get() = if(DarkUi)Color(0xff12171f) else Panel
private val mainTabs=listOf("slots" to "槽位","channels" to "信道","mirror" to "镜像","map" to "地图","acars" to "ACARS",
    "pass" to "过境","fw" to "固件","settings" to "设置","updates" to "更新")
private val installTabs=setOf("slots","fw","updates")

@Composable
internal fun CompactButton(label:String,enabled:Boolean=true,primary:Boolean=false,action:()->Unit){
    val shape=RoundedCornerShape(8.dp)
    Box(Modifier.defaultMinSize(minHeight=36.dp).clip(shape)
        .background(if(primary && enabled)Color(0xff1f6fd0) else MaterialTheme.colorScheme.surfaceVariant)
        .border(1.dp,if(primary && enabled)Color(0xff2a83ea) else Outline,shape)
        .clickable(enabled=enabled,role=Role.Button,onClick=action).padding(horizontal=10.dp,vertical=6.dp),
        contentAlignment=Alignment.Center){
        Text(label,fontSize=13.sp,color=if(primary && enabled)Color.White else if(enabled)Ink else Muted,maxLines=1)
    }
}

@Composable
private fun Connections(vm:RadioViewModel,ui:InstallerUi,tab:String,compact:Boolean) {
    val state by vm.ble.state.collectAsState()
    val busy by vm.isBusy.collectAsState()
    val retrying by vm.ble.retrying.collectAsState()
    val maintenance=tab=="slots"
    var usb by rememberSaveable { mutableStateOf(false) }
    val installing=ui.linked || ui.port!=null
    val connected=installing || state.isConnected
    val connecting=state is BleConnectionState.Connecting && !installing
    val mode=if(installing || state.isUsb)"有线 USB" else "蓝牙"
    val sending by vm.packetSending.collectAsState()
    val enabled=!ui.busy && !busy && !sending
    LaunchedEffect(state,ui.linked) {
        if(installing || state.isUsb) usb=true
        else if(state.isConnected || connecting) usb=false
    }
    val title: @Composable ()->Unit={
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("K10 Pro 工作台",fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink,maxLines=1)
            Text(" v"+BuildConfig.VERSION_NAME,fontSize=11.sp,color=Muted,maxLines=1)
        }
    }
    val indicator: @Composable ()->Unit={
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Box(Modifier.size(9.dp).background(when{
                connected->MaterialTheme.colorScheme.secondary
                connecting->MaterialTheme.colorScheme.tertiary
                else->Color(0xff536273)
            },RoundedCornerShape(50)))
            Text(when{
                ui.busy->"传输中 · USB"
                connected->"已连接 · $mode"
                retrying->"蓝牙重连中"
                connecting->"正在连接"
                state is BleConnectionState.Error->"连接失败"
                else->"未连接"
            },color=Muted,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
    val controls: @Composable ()->Unit={
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
            Row(Modifier.clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                .border(1.dp,Outline,RoundedCornerShape(9.dp)).padding(3.dp)){
                listOf("蓝牙","有线 USB").forEachIndexed { i,text->
                    val on=usb==(i==1)
                    Box(Modifier.clip(RoundedCornerShape(7.dp)).background(if(on)MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .clickable(enabled=enabled && (!connecting || !state.isUsb),role=Role.RadioButton){
                            usb=i==1
                        }.semantics {selected=on}.padding(horizontal=9.dp,vertical=6.dp)) {
                        Text(text,fontSize=12.sp,lineHeight=18.sp,color=if(on)MaterialTheme.colorScheme.onSecondaryContainer else Muted,maxLines=1)
                    }
                }
            }
            val same=connected && usb==(installing || state.isUsb)
            CompactButton(when {
                same && !usb -> "管理"
                same -> "已连接"
                connected -> "切换"
                else -> "连接"
            }, enabled && !(same && usb) && (!connecting || (usb && !state.isUsb)) &&
                    (!maintenance || !usb || ui.ready),true) {
                when {
                    maintenance && usb -> ui.connect(true)
                    usb -> vm.ble.connectUsb()
                    else -> {
                        if(installing)ui.detach(vm)
                        if(state.isUsb)vm.ble.disconnect()
                        vm.setShowBleSheet(true)
                    }
                }
            }
            CompactButton("断开",enabled && (connected || connecting || retrying)) {
                vm.mirror.talk(false)
                if(installing) {
                    val shared=ui.port?.shared==true
                    ui.connect(false)
                    if(shared)vm.ble.disconnect()
                } else vm.ble.disconnect()
            }
        }
    }
    Column(Modifier.fillMaxWidth().background(Nav).padding(horizontal=12.dp,vertical=if(compact)4.dp else 8.dp),
        verticalArrangement=Arrangement.spacedBy(5.dp)){
        if(compact && LocalConfiguration.current.screenWidthDp>=610) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                title();controls();indicator()
            }
        } else {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                title();indicator()
            }
            controls()
        }
        if(state is BleConnectionState.Error && !installing)
            Text((state as BleConnectionState.Error).message,color=MaterialTheme.colorScheme.error,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}

@Composable
private fun LogDrawer(vm:RadioViewModel,expanded:Boolean,toggle:()->Unit){
    val logs by vm.logs.collectAsState()
    Column(Modifier.fillMaxWidth().background(Nav)){
        HorizontalDivider(color=Outline)
        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Text("全链路日志  "+logs.size+" 行",Modifier.weight(1f),color=Muted,fontSize=12.sp,maxLines=1)
            CompactButton(if(expanded)"收起" else "展开",action=toggle)
            CompactButton("清空",logs.isNotEmpty()){vm.clearLogs()}
        }
        if(expanded){
            val scroll=rememberScrollState()
            LaunchedEffect(logs.size,logs.lastOrNull()){scroll.scrollTo(scroll.maxValue)}
            SelectionContainer(Modifier.heightIn(max=(LocalConfiguration.current.screenHeightDp/4).dp)
                .verticalScroll(scroll).padding(horizontal=12.dp,vertical=6.dp)){
                Text(if(logs.isEmpty())"暂无记录" else logs.joinToString("\n"),fontSize=12.sp,lineHeight=18.sp,color=Ink)
            }
        }
    }
}

@Composable
fun MainScreen(vm:RadioViewModel) {
    var tab by rememberSaveable { mutableStateOf("mirror") }
    var page by rememberSaveable { mutableStateOf("mirror") }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var selectedPass by remember { mutableStateOf<SatellitePass?>(null) }
    var mapTarget by rememberSaveable { mutableIntStateOf(0) }
    var mapPass by remember { mutableStateOf<SatellitePass?>(null) }
    val ui=remember {InstallerUi()}
    val sheet by vm.showBleSheet.collectAsState()
    val config=LocalConfiguration.current
    val compact=config.screenHeightDp<480
    val shortScreen=config.screenHeightDp < 640
    // Switching activities or leaving this page must not leave the
    // shared link permanently in notification-only mode.
    LaunchedEffect(tab){
        if(tab!="acars" && vm.acars.enabled.value)vm.receiveAcars(false)
    }
    val radar=tab=="pass" && selectedPass!=null && shortScreen
    val mapFocus=tab=="map" && (shortScreen || mapTarget != 0 && config.screenHeightDp < 720)
    val installer=tab in installTabs
    val transfer by vm.isBusy.collectAsState()
    val sending by vm.packetSending.collectAsState()
    val link by vm.ble.state.collectAsState()
    LaunchedEffect(tab,ui.ready) {
        if(tab=="slots" && ui.ready && !ui.busy && ui.port==null && link.isUsb && link.isConnected)
            ui.connect(true)
    }
    fun go(next:String){
        if(ui.busy || vm.isBusy.value || vm.packetSending.value)return
        vm.mirror.talk(false)
        if(next !in installTabs && installer){
            val handoff=ui.linked && ui.isWorkbench && ui.port?.shared!=true
            ui.detach(vm,handoff)
        }
        if(next!="pass" || tab=="pass")selectedPass=null
        if(tab=="pass" && vm.tracker.capture.value?.phase != SatelliteTracker.CapturePhase.ACTIVE)
            vm.tracker.setTracking(false)
        if(next=="mirror")page="mirror"
        if(next!="map"){mapTarget=0;mapPass=null}
        expanded=false
        tab=next
    }
    BackHandler(expanded || installer || tab!="mirror" || page!="mirror") {
        when{
            expanded->expanded=false
            installer->if(ui.ready)ui.back() else go("mirror")
            else->go("mirror")
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding()){
        if(!radar){
            Connections(vm,ui,tab,compact)
            HorizontalDivider(color=Outline)
            Row(Modifier.fillMaxWidth().background(Nav)){
                mainTabs.forEach { (key,title)->
                    val active=tab==key
                    Box(Modifier.weight(if(key=="acars")1.55f else 1f).height(if(compact)35.dp else 44.dp)
                        .background(if(active)MaterialTheme.colorScheme.surfaceVariant else Nav)
                        .clickable(enabled=!ui.busy && !transfer && !sending,role=Role.Tab){go(key)}
                        .semantics{selected=active},contentAlignment=Alignment.Center){
                        Text(title,fontSize=if(config.screenWidthDp<360 || key=="acars")12.sp else 14.sp,
                            color=if(active)Accent else Muted,maxLines=1)
                        if(active)Box(Modifier.fillMaxWidth().height(2.dp).background(Color(0xff2a83ea)).align(Alignment.BottomCenter))
                    }
                }
            }
            HorizontalDivider(color=Outline)
        }
        CompositionLocalProvider(LocalContentColor provides Ink) {
        Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(WindowInsets.safeDrawing)){
            when(tab){
                "acars"->AcarsScreen(vm)
                "channels"->ChannelsScreen(vm)
                "mirror"->when(page){
                    "radio"->RadioHomeScreen(vm){page="mirror"}
                    "audio"->AudioDetailScreen(vm){page="mirror"}
                    "sstv"->AudioDetailScreen(vm, focusSstv=true){page="mirror"}
                    else->MirrorScreen(vm,{page="radio"},{page="audio"},{page="sstv"})
                }
                "map"->MapAprsScreen(vm,mapTarget,mapPass,{mapTarget=it;mapPass=null}){pass->
                    go("pass");selectedPass=pass
                }
                "pass"->SatelliteScreen(vm,selectedPass,{id->mapPass=selectedPass;go("map");mapTarget=id}){selectedPass=it}
                "settings"->SettingsScreen(vm,::go)
                else->InstallerView(vm,ui,tab,Modifier.fillMaxSize(),::go)
            }
        }
        }
        if(!radar && !compact && !mapFocus)LogDrawer(vm,expanded){expanded=!expanded}
    }
    if(sheet)BleConnectSheet(vm){vm.ble.stopScan();vm.setShowBleSheet(false)}
}
