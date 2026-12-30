package io.github.f0c.k10bleplus.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import io.github.f0c.k10bleplus.acars.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AcarsSettings(inbox:AcarsInbox,close:()->Unit){
    val context=LocalContext.current
    val focus=LocalFocusManager.current
    val scope=rememberCoroutineScope()
    // Editing or cancelling must not silently change the active service.
    var provider by remember{mutableStateOf(if(inbox.authorizing.value)AcarsProvider.ROUTER else inbox.provider.value)}
    val busy by inbox.busy.collectAsState()
    val keyRevision by inbox.keyRevision.collectAsState()
    val pending by inbox.authorizing.collectAsState()
    val note by inbox.note.collectAsState()
    var model by remember(provider){mutableStateOf(inbox.model(provider))}
    var base by remember(provider){mutableStateOf(inbox.base(provider))}
    var responses by remember(provider){mutableStateOf(inbox.responses.value)}
    var token by remember(provider){mutableStateOf("")}
    var code by remember(provider){mutableStateOf("")}
    var loading by remember{mutableStateOf(false)}
    var models by remember(provider,base,token){mutableStateOf<List<AcarsModel>>(emptyList())}
    var error by remember(provider,base,token){mutableStateOf("")}
    var choosing by remember{mutableStateOf(false)}
    val custom=provider==AcarsProvider.CUSTOM
    val blocked=busy || loading
    val savedHere=remember(keyRevision,provider,base){inbox.hasKey(provider,base)}
    val config=LocalConfiguration.current
    LaunchedEffect(Unit){if(!inbox.authorizing.value && !busy)inbox.note.value=""}
    fun fetch(){
        focus.clearFocus()
        if(blocked)return
        error=""
        inbox.note.value=""
        loading=true
        val requestBase=base
        val requestKey=token
        scope.launch{
            try{
                models=inbox.fetchModels(provider,requestBase,requestKey)
                choosing=true
            }catch(e:CancellationException){throw e}
            catch(e:AiFailure){error=e.reason}
            catch(_:Exception){error="获取失败，请检查网络和服务地址。仍可手动填写模型 ID。"}
            finally{loading=false}
        }
    }
    AlertDialog(onDismissRequest={if(choosing)choosing=false else close()},
        properties=DialogProperties(usePlatformDefaultWidth=false),
        modifier=Modifier.fillMaxWidth().heightIn(max=(config.screenHeightDp*.86f).dp)
            .padding(horizontal=10.dp).imePadding(),
        title={Text(if(choosing)"选择模型 · "+provider.title else "AI 解析设置",fontSize=19.sp)},
        text={
            if(choosing){
                ModelPicker(models,model){model=it;choosing=false;focus.clearFocus()}
            }else Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                AcarsProvider.entries.chunked(2).forEach{pair->
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        pair.forEach{item->
                            FilterChip(item==provider,{focus.clearFocus();inbox.cancelLogin();inbox.note.value="";provider=item},
                                label={Text(item.title,fontSize=13.sp)},enabled=!blocked,modifier=Modifier.weight(1f))
                        }
                    }
                }
                if(custom){
                    OutlinedTextField(base,{
                        if(it.trim().trimEnd('/')!=base.trimEnd('/'))token=""
                        base=it.trim()
                    },enabled=!blocked,singleLine=true,
                        label={Text("HTTPS 根地址，含版本路径")},placeholder={Text("https://example.com/v1")},
                        modifier=Modifier.fillMaxWidth())
                    Text("切换地址后请重新输入密钥。",color=Muted,fontSize=12.sp)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        FilterChip(!responses,{responses=false},label={Text("Chat",fontSize=13.sp)},enabled=!blocked)
                        FilterChip(responses,{responses=true},label={Text("Responses",fontSize=13.sp)},enabled=!blocked)
                    }
                }else Text(base,color=Muted,fontSize=13.sp)
                OutlinedTextField(token,{token=it.trim()},enabled=!blocked,singleLine=true,
                    label={Text(if(savedHere)"已保存密钥，留空保留" else "API Key")},
                    visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
                if(provider==AcarsProvider.ROUTER){
                    OutlinedButton({
                        val url=inbox.login()
                        runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
                            .onFailure{inbox.cancelLogin();inbox.note.value="无法打开浏览器"}
                    },enabled=!blocked){Text(if(pending)"重新打开登录页" else "登录 OpenRouter 授权")}
                    if(pending){
                        OutlinedTextField(code,{code=it.trim()},label={Text("一次性授权码")},singleLine=true,
                            visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
                        Button({inbox.authorize(code);code="";token="";models=emptyList()},enabled=code.isNotBlank()&&!blocked){Text("完成授权")}
                    }
                }
                if(note.isNotEmpty() && error.isEmpty())Text(note,color=Accent)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button({fetch()},enabled=!blocked,modifier=Modifier.weight(1f)){
                        Text(if(loading)"正在获取…" else if(models.isEmpty())"获取模型" else "重新获取")
                    }
                    if(models.isNotEmpty())OutlinedButton({choosing=true},enabled=!blocked){
                        Text("列表 "+models.size)
                    }
                }
                if(blocked)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
                OutlinedTextField(model,{model=it},enabled=!blocked,singleLine=true,label={Text("模型 ID")},
                    modifier=Modifier.fillMaxWidth())
                Text("获取列表只查询模型。可搜索点选，也可手填模型 ID。选好后点保存。",color=Muted,fontSize=13.sp,lineHeight=18.sp)
                if(savedHere)TextButton({inbox.clearKey(provider);token="";models=emptyList();error=""},enabled=!blocked){Text("移除本机密钥")}
                Text("密钥加密保存在本机。AI 解析可能收费，确认后才会发送选中的报文和译读。",color=Muted,fontSize=12.sp,lineHeight=18.sp)
            }
        },dismissButton={if(!choosing)TextButton(onClick=close){Text("关闭")}},
        confirmButton={
            if(choosing)TextButton({choosing=false}){Text("返回")}
            else Button({
                focus.clearFocus()
                error=""
                if(inbox.save(provider,base,model,token,responses)){token="";close()}
            },enabled=!blocked){Text("保存")}
        })
}

@Composable
private fun ModelPicker(options:List<AcarsModel>,selected:String,pick:(String)->Unit){
    var query by remember{mutableStateOf("")}
    var onlyText by remember{mutableStateOf(options.any{it.textCandidate})}
    val filtered=remember(options,query,onlyText){
        val term=query.trim()
        options.filter{(!onlyText || it.textCandidate) &&
            (it.id.contains(term,true) || it.name.contains(term,true))}
    }
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
        OutlinedTextField(query,{query=it},singleLine=true,label={Text("搜索模型名或 ID")},modifier=Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Text("显示 "+filtered.size+" / "+options.size,style=MaterialTheme.typography.bodySmall)
            FilterChip(onlyText,{onlyText=!onlyText},label={Text("文本候选")})
        }
        if(filtered.isEmpty())Text("没有匹配结果，试试清空搜索或关闭文本筛选。",color=Muted)
        LazyColumn(Modifier.weight(1f,fill=false)){
            items(filtered,key={it.id}){item->
                Column(Modifier.fillMaxWidth().clickable{pick(item.id)}.padding(vertical=10.dp)){
                    Text(item.id,color=if(item.id==selected)Accent else Ink,fontWeight=FontWeight.Medium)
                    if(item.name.isNotBlank() && item.name!=item.id)
                        Text(item.name,style=MaterialTheme.typography.bodySmall,color=Muted)
                }
                HorizontalDivider(color=Outline)
            }
        }
    }
}
