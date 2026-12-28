package io.github.f0c.k10bleplus.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.f0c.k10bleplus.store.RadioViewModel
import io.github.f0c.k10bleplus.protocol.RadioAprs
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.MapTileIndex

internal object GaodeTiles:OnlineTileSourceBase("AmapRoad",1,18,256,".png",
    arrayOf("https://webrd01.is.autonavi.com/appmaptile")) {
    override fun getTileURLString(index:Long):String {
        val x=MapTileIndex.getX(index)
        val y=MapTileIndex.getY(index)
        val z=MapTileIndex.getZoom(index)
        val host=(x*7+y*13)%4+1
        return "https://webrd0$host.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=7&x=$x&y=$y&z=$z"
    }
}

@Composable
internal fun RfControls(vm:RadioViewModel,messages:Boolean){
    val cfg by vm.rfConfig.collectAsState()
    val full by vm.full.collectAsState()
    val ready by vm.liveReady.collectAsState()
    val note by vm.rfNote.collectAsState()
    val background by vm.background.collectAsState()
    val notify=androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ){ vm.setBackground(true) }
    val context=androidx.compose.ui.platform.LocalContext.current
    var to by rememberSaveable{ mutableStateOf("") }
    var text by rememberSaveable{mutableStateOf("")}
    var confirm by remember{mutableStateOf("")}
    val obs by vm.satelliteObserver.collectAsState()
    LaunchedEffect(ready){
        if(ready && cfg==null){
            // On a direct switch from the mirror, let its last USB/BLE
            // command and the speaker restore complete before a CPS read.
            while(vm.mirror.active)kotlinx.coroutines.delay(150)
            if(vm.rfConfig.value==null)vm.loadAprs()
        }
    }
    val current=cfg
    LaunchedEffect(current){confirm=""}
    if(confirm.isNotEmpty() && current!=null){
        val enable=confirm=="全功能"
        AlertDialog(onDismissRequest={confirm=""},title={Text(if(enable)"开启 K10 Pro 全功能" else "确认发送"+confirm)},
            text={Text("使用手台呼号 "+current.call+"，路径 "+current.path.ifEmpty{"直达"}+"。请确认频率和发射权限。\n"+
                when(confirm){
                    "短信"->"收件人 $to\n$text"
                    "信标"->"发送当前位置 "+(obs?.let{"%.5f, %.5f".format(it.lat,it.lon)}?:"等待定位")
                    else->"自动回复发给本台的编号短信，并按本台呼号或 WIDE1-1 路径同频中继。重连同一手台且呼号一致后自动恢复。不会启用定时发射。"
                })},
            confirmButton={TextButton(onClick={
                when(confirm){"短信"->vm.sendMessage(to,text);"信标"->vm.sendBeacon();else->vm.setFull(true)}
                confirm=""
            }){Text(if(enable)"确认开启" else "确认发送")}},
            dismissButton={TextButton(onClick={confirm=""}){Text("取消")}})
    }
    Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(if(messages)"通过手台发短信" else "K10 Pro 全功能",Modifier.weight(1f))
            if(!messages)Switch(full,{if(it)confirm="全功能" else vm.setFull(false)},enabled=full||current!=null)
            TextButton(onClick={vm.loadAprs()},enabled=ready){Text("读配置")}
        }
        if(!messages){
            Text("短信、自动回执、同频数字中继和手动信标。只处理手台实时收到的射频包。",style=MaterialTheme.typography.bodySmall)
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("后台接收与转发",Modifier.weight(1f))
                Switch(background,{ on->
                    if(on && android.os.Build.VERSION.SDK_INT>=33 &&
                        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                        notify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else vm.setBackground(on)
                })
            }
            OutlinedButton(onClick={confirm="信标"},enabled=current!=null && obs!=null){Text(if(obs==null)"信标 · 等待定位" else "发送位置信标")}
        }else{
            OutlinedTextField(to,{to=it.uppercase().take(9)},label={Text("对方呼号和 SSID")},singleLine=true,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(text,{text=it.take(67)},label={Text("短信 · "+text.toByteArray().size+"/67 字节")},modifier=Modifier.fillMaxWidth(),maxLines=2)
            Button(onClick={confirm="短信"},enabled=current!=null && RadioAprs.validCall(to) &&
                text.isNotBlank() && text.toByteArray().size<=67){Text("发送短信")}
        }
        Text((current?.let{it.call+" · "}?:"")+note,style=MaterialTheme.typography.bodySmall,color=Accent)
    }
}
