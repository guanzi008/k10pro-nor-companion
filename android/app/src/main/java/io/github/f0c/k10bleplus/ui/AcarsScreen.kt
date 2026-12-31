package io.github.f0c.k10bleplus.ui

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.f0c.k10bleplus.acars.*
import io.github.f0c.k10bleplus.store.RadioViewModel
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

// No Java bridge and no network. The same local modules serve the installer
// and the radio inbox. Evaluate only a JSON string argument, never RAW as JS.
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun decodeLocal(raw:String):List<Pair<String,String>>{
    val context=LocalContext.current
    var rows by remember(raw){mutableStateOf<List<Pair<String,String>>>(emptyList())}
    var loaded by remember{mutableStateOf(false)}
    val web=remember{
        WebView(context).apply{
            settings.javaScriptEnabled=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            settings.blockNetworkLoads=true
            webViewClient=object:WebViewClient(){
                override fun shouldInterceptRequest(view:WebView,req:WebResourceRequest):WebResourceResponse{
                    val path=req.url.path?.removePrefix("/")
                    if(req.url.host=="acars.invalid" && path in setOf("acars.mjs","airports.mjs"))
                        return WebResourceResponse("application/javascript","UTF-8",context.assets.open("installer/"+path))
                    return WebResourceResponse("text/plain","UTF-8",ByteArrayInputStream(byteArrayOf()))
                }
                override fun onPageFinished(view:WebView,url:String){loaded=true}
                override fun shouldOverrideUrlLoading(view:WebView,req:WebResourceRequest)=true
            }
            loadDataWithBaseURL("https://acars.invalid/","""<!doctype html><meta charset="utf-8">
               <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self' 'unsafe-inline'">
               <script type="module">import {interpret} from './acars.mjs';window.readAcars=interpret;</script>""",
               "text/html","UTF-8",null)
        }
    }
    DisposableEffect(web){onDispose{web.destroy()}}
    LaunchedEffect(raw,loaded){
        if(raw.isBlank())return@LaunchedEffect
        if(!loaded){delay(4500);rows=listOf("本地译读" to "启动超时，请重新进入 ACARS");return@LaunchedEffect}
        delay(100)
        val input=JSONObject.quote(raw.take(2048)).replace("\u2028","\\u2028").replace("\u2029","\\u2029")
        web.evaluateJavascript("window.readAcars("+input+")"){v->
            rows=runCatching{
                val a=JSONArray(v)
                List(a.length()){i->a.getJSONArray(i).let{it.getString(0) to it.getString(1)}}
                    .ifEmpty{listOf("未识别格式" to "请核对标签和正文，或查看原始报文")}
            }.getOrElse{listOf("本地译读" to "加载失败，请重新进入 ACARS")}
        }
    }
    return rows
}

@Composable private fun Block(content:@Composable ColumnScope.()->Unit){
    Column(Modifier.fillMaxWidth().background(Panel,RoundedCornerShape(14.dp)).padding(14.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
}

@Composable
private fun AiReading(text: String) {
    // The inbox prefixes the answer with the provider and model used at send time.
    val heading=text.substringBefore('\n')
    val answer=text.substringAfter('\n',text)
    val sections=remember(answer){AcarsReading.sections(answer)}
    var original by remember(text){mutableStateOf(false)}
    val clipboard=LocalClipboardManager.current
    Block {
        Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Text("AI 解读",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=18.sp)
            TextButton({clipboard.setText(AnnotatedString(answer))}){Text("复制译文")}
            TextButton({original=!original}){Text(if(original)"分组阅读" else "查看原文")}
        }
        Text(heading,color=Muted,fontSize=12.sp,lineHeight=18.sp)
        if(original) SelectionContainer{Text(answer,fontSize=15.sp,lineHeight=24.sp)}
        else SelectionContainer {
            Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)){
                for((index,section) in sections.withIndex()){
                    val uncertain=section.title.contains("待") || section.title.contains("推测") ||
                        section.title.contains("核对") || section.title.contains("不确定")
                    val tone=if(uncertain)MaterialTheme.colorScheme.tertiary else Accent
                    if(index>0) HorizontalDivider()
                    Text(section.title,color=tone,fontSize=15.sp,lineHeight=21.sp,fontWeight=FontWeight.Bold)
                    for((key,value) in section.lines){
                        if(key.isEmpty()){
                            Text(value,fontSize=16.sp,lineHeight=25.sp,
                                fontWeight=if(index==0)FontWeight.Medium else FontWeight.Normal)
                        }else if(key.length>9 || value.length>30){
                            Column(verticalArrangement=Arrangement.spacedBy(3.dp)){
                                Text(key,color=Muted,fontSize=13.sp,lineHeight=19.sp)
                                Text(value,fontSize=15.sp,lineHeight=23.sp)
                            }
                        }else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                            Text(key,Modifier.weight(.34f),color=Muted,fontSize=14.sp,lineHeight=21.sp)
                            Text(value,Modifier.weight(.66f),fontSize=15.sp,lineHeight=22.sp,
                                fontWeight=FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AcarsScreen(vm:RadioViewModel){
    val box=vm.acars
    val items by box.blocks.collectAsState()
    val enabled by box.enabled.collectAsState()
    val link by vm.ble.state.collectAsState()
    val stats by box.stats.collectAsState()
    val hint by box.hint.collectAsState()
    val note by box.note.collectAsState()
    val provider by box.provider.collectAsState()
    val activeModel by box.activeModel.collectAsState()
    val infer by box.inferUnits.collectAsState()
    val configured by box.configured.collectAsState()
    val result by box.result.collectAsState()
    val busy by box.busy.collectAsState()
    val clipboard=LocalClipboardManager.current
    val stamp=remember{SimpleDateFormat("HH:mm:ss",Locale.ROOT)}
    var picked by remember{mutableStateOf<AcarsBlock?>(null)}
    var typed by remember{mutableStateOf("")}
    var manual by remember{mutableStateOf(false)}
    var settings by remember{mutableStateOf(false)}
    var ask by remember{mutableStateOf<AcarsAnalysis?>(null)}
    var clear by remember{mutableStateOf(false)}
    val current=picked?:items.firstOrNull()
    var captured by remember{mutableStateOf<AcarsBlock?>(null)}
    val raw=if(manual)typed else current?.raw.orEmpty()
    val flightKey=FlightKey(raw,if(manual)null else current?.received)
    val reports by box.flights.reports.collectAsState()
    val querying by box.flights.pending.collectAsState()
    val rows=decodeLocal(raw)
    val input=remember(flightKey,rows){FlightInput.from(flightKey,rows)}
    val evidence=reports[flightKey]?.takeIf{it.input==input}
    val analysis=remember(input,rows,infer,evidence){
        val parsed=AcarsSkill.analyse(raw,rows)
        val enabledHints=infer && parsed.allowInference
        parsed.copy(received=flightKey.received,allowInference=enabledHints,
            estimates=if(enabledHints)parsed.estimates else emptyList(),
            aircraft=evidence?.forAi(parsed.fields,enabledHints).orEmpty())
    }
    val checks=remember(analysis,evidence){
        if(analysis.allowInference && evidence!=null)FlightRules.checks(evidence,analysis.fields) else emptyList()
    }
    val scroll=rememberScrollState()
    val example="2.B12345 111 M01AMU1234POS  CAS 270,LAT N 31.413,LON E120.016,ALT 35000,FOB 015839,UTC 235901,PD -125.0,WD -105,WS  075,TAT - 36"
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Block{
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("ACARS 航空报文",fontWeight=FontWeight.Bold,fontSize=18.sp)
                    Text(when{
                        !enabled->"蓝牙接收已关闭"
                        !link.isConnected->"等待蓝牙连接"
                        items.isEmpty()->"已订阅，等待第一条报文"
                        else->"正在接收 · 最近 "+items.size+" 条"
                    },color=if(enabled)Accent else Muted,fontSize=13.sp)
                }
                Switch(enabled,onCheckedChange=vm::receiveAcars)
            }
            if(hint.isNotEmpty())Text(hint,color=MaterialTheme.colorScheme.error)
            Text("先打开接收开关，在顶部连接蓝牙。手台打开 ACARS RX，按 MENU 开始，按 7 看到 BT。结束时先按 EXIT 退出手台插件。",fontSize=13.sp,color=Muted,lineHeight=20.sp)
            if(enabled)Text("序号跳过 "+stats.second+" 条  ·  校验异常 "+stats.first+" 条",fontSize=12.sp,color=Muted)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(!manual,{manual=false;picked=null},label={Text("接收记录")})
                FilterChip(manual,{manual=true},label={Text("粘贴原文")})
                TextButton({settings=true}){Text("AI 设置")}
            }
        }
        if(manual)Block{
            OutlinedTextField(typed,{typed=it.take(2048)},minLines=3,maxLines=6,
                label={Text("标签和正文，或完整 RAW")},modifier=Modifier.fillMaxWidth())
            Row{TextButton({typed=example}){Text("东航示例")};TextButton({typed=""}){Text("清空")}}
        }else if(items.isNotEmpty())Block{
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton({picked=null}){Text(if(picked==null)"跟随最新" else "返回最新")}
                TextButton({clear=true}){Text("清空记录")}
            }
            Column(Modifier.heightIn(max=165.dp).verticalScroll(rememberScrollState())){
                items.forEach{frame->
                    Row(Modifier.fillMaxWidth().clickable{picked=frame}.padding(vertical=8.dp),horizontalArrangement=Arrangement.SpaceBetween){
                        Text(stamp.format(Date(frame.received)),color=Muted,fontSize=13.sp)
                        Text(frame.flight.ifEmpty{frame.registration},color=if(current==frame)Accent else Ink,fontWeight=FontWeight.Bold)
                        Text(frame.label+" · "+frame.rssi+" dBm",fontSize=13.sp)
                    }
                }
            }
            current?.let{Text(String.format(Locale.ROOT,"%.3f MHz · #%d · 修复 %d 位 · %s",it.frequency/100000.0,it.sequence,it.fixed,
                if(it.raw.last().code==23)"ETB 报文未完" else "ETX 完整块"),color=Muted,fontSize=13.sp)}
        }else Block{
            Text("等待手台上报",fontWeight=FontWeight.Bold)
            Text("接收记录只保留在本次运行中。也可以粘贴 RAW 报文，离线查看中文译读。",color=Muted)
            OutlinedButton({manual=true;typed=example}){Text("试读东航示例")}
        }
        if(raw.isNotBlank()){
            Block{
                FlightCard(input,evidence,querying==flightKey,checks){
                    // Freeze the selected block before the next notification arrives.
                    if(!manual)picked=current
                    box.flights.start(input)
                }
            }
            Block{
                Text("本地译读",fontWeight=FontWeight.Bold,color=Accent)
                SelectionContainer{
                    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                        for((k,v) in rows)Row(Modifier.fillMaxWidth()){
                            Text(k,Modifier.weight(.34f),color=Muted,fontSize=13.sp,lineHeight=20.sp)
                            Text(v,Modifier.weight(.66f),fontSize=14.sp,lineHeight=20.sp)
                        }
                    }
                }
            }
            // Prefer an actual matching observation to a generic scale hint.
            val localEstimates=analysis.estimates.filterNot{(key,_)->
                checks.any{it.first==key && it.second.contains("与观测接近")}
            }
            if(localEstimates.isNotEmpty())Block{
                Text("单位推测 · 请核对",fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.tertiary)
                SelectionContainer{
                    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                        for((k,v) in localEstimates){
                            Text(k,fontWeight=FontWeight.Medium,fontSize=14.sp)
                            Text(v,color=Muted,fontSize=13.sp,lineHeight=19.sp)
                        }
                    }
                }
            }
            Block{
                val readable=if(manual)raw else current?.printable.orEmpty()
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    Text("原始报文",fontWeight=FontWeight.Bold)
                    TextButton({clipboard.setText(AnnotatedString(readable))}){Text("复制 RAW")}
                }
                SelectionContainer{Text(readable,fontFamily=FontFamily.Monospace,fontSize=13.sp,lineHeight=19.sp)}
                HorizontalDivider()
                Text(provider.title+" · "+activeModel,color=Muted,fontSize=13.sp)
                Button({if(configured){captured=if(manual)null else current;ask=analysis}else settings=true},enabled=!busy && querying!=flightKey && rows.isNotEmpty(),modifier=Modifier.fillMaxWidth()){
                    Text(if(querying==flightKey)"正在核对飞机资料…" else if(busy)"正在请求…" else if(configured)"AI 解析这条报文" else "配置 AI 解析")
                }
                if(note.isNotEmpty())Text(note,color=Muted)
            }
            result?.takeIf{it.first==analysis}?.let{ AiReading(it.second) }
        }
    }
    if(settings)AcarsSettings(box){settings=false}
    if(clear)AlertDialog(onDismissRequest={clear=false},title={Text("清空本次接收记录？")},
        confirmButton={TextButton({box.blocks.value=emptyList();box.result.value=null;box.flights.clear();picked=null;clear=false}){Text("清空")}},
        dismissButton={TextButton({clear=false}){Text("取消")}})
    ask?.let{data->
        AlertDialog(onDismissRequest={ask=null},title={Text("发送给 "+provider.title+"？")},
            text={Column(Modifier.verticalScroll(rememberScrollState())){
                Text("发送这条报文及其本地译读"+(if(data.estimates.isEmpty())"" else "和单位推测")+"。可能含航班和位置，服务商可能收费。")
                if(data.aircraft.isNotEmpty())Text("还将附上本次查询的参考资料。未匹配的航迹不会发送。")
                Text(activeModel,color=Accent)
                Text(box.base(provider),color=Muted)
                Text(data.raw.map{if(it.code<32)' ' else it}.joinToString(""),fontFamily=FontFamily.Monospace)
                for((k,v) in data.aircraft)Text(k+" · "+v,fontSize=13.sp)
            }},
            confirmButton={TextButton({if(!manual)picked=captured;box.explain(data);ask=null}){Text("发送并解析")}},
            dismissButton={TextButton({ask=null}){Text("取消")}})
    }
}
