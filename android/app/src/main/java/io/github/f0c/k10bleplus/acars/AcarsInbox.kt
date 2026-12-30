package io.github.f0c.k10bleplus.acars

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class AcarsProvider(val title:String,val endpoint:String,val model:String){
    OPENAI("OpenAI","https://api.openai.com/v1","gpt-5-mini"),
    DEEPSEEK("DeepSeek","https://api.deepseek.com","deepseek-flash"),
    ROUTER("OpenRouter","https://openrouter.ai/api/v1","openai/gpt-5-mini"),
    CUSTOM("兼容接口","","")
}

internal class AiFailure(val reason:String):Exception()

internal object AcarsApi {
    fun base(address:String):String {
        val uri=URI(address.trim().trimEnd('/'))
        require(uri.scheme=="https" && !uri.host.isNullOrEmpty() && uri.rawUserInfo==null &&
            uri.query==null && uri.fragment==null && uri.port in -1..65535 && uri.port!=0 &&
            uri.normalize()==uri){"请填写 HTTPS 接口根地址"}
        return uri.toASCIIString()
    }
    fun request(provider:AcarsProvider,model:String,analysis:AcarsAnalysis,responses:Boolean):JSONObject{
        fun pairs(rows:List<Pair<String,String>>)=JSONArray().apply {
            rows.forEach{(key,value)->put(JSONArray().put(key.take(32)).put(value.take(384)))}
        }
        val guide=if(analysis.allowInference)AcarsSkill.instruction else
            AcarsSkill.instruction+"\n当前报文禁用单位推测。仅按明示单位和已确认格式换算，缺少依据的数字保留原值，不给出推测。"
        val user=JSONObject().put("ACARS RAW",analysis.raw.take(2048))
            .put("本地译读",pairs(analysis.fields))
            .put("单位候选（未确认）",pairs(analysis.estimates))
            .apply{if(analysis.aircraft.isNotEmpty())put("飞机与航迹参考",pairs(analysis.aircraft))}.toString()
        val json=JSONObject().put("model",model)
        return if(provider==AcarsProvider.OPENAI || provider==AcarsProvider.CUSTOM && responses)
            json.put("instructions",guide).put("input",user).put("store",false).put("max_output_tokens",2200)
        else json.put("messages",JSONArray().put(JSONObject().put("role","system").put("content",guide))
            .put(JSONObject().put("role","user").put("content",user))).put("max_tokens",2200)
    }
    fun answer(res:JSONObject):String {
        val list=res.optJSONArray("output")
        val output=buildList<String>{
            if(list!=null) for(i in 0 until list.length()){
                val parts=list.optJSONObject(i)?.optJSONArray("content")?:continue
                for(j in 0 until parts.length()){
                    val v=parts.optJSONObject(j)?:continue
                    if(v.optString("type")=="output_text")add(v.optString("text"))
                }
            }
        }.joinToString("\n")
        val content=res.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content")
        return (content?.takeUnless{it=="null"}?:output).trim().takeIf{it.isNotEmpty()}?.take(12000)?:throw AiFailure("服务未返回译文，请检查模型或重试")
    }
    fun challenge(verifier:String):String=Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    fun post(endpoint:String,token:String?,json:JSONObject):JSONObject =
        exchange(endpoint,token,json)

    fun models(p:AcarsProvider,address:String,token:String):List<AcarsModel> =
        AcarsModels.collect{after->
            exchange(AcarsModels.endpoint(p,address,after),token,null)
        }

    private fun exchange(endpoint:String,token:String?,json:JSONObject?):JSONObject{
        val connection=URI(endpoint).toURL().openConnection() as HttpsURLConnection
        return try {
            connection.connectTimeout=12000
            connection.readTimeout=65000
            connection.instanceFollowRedirects=false
            connection.useCaches=false
            connection.requestMethod=if(json==null)"GET" else "POST"
            connection.setRequestProperty("Accept","application/json")
            if(token!=null)connection.setRequestProperty("Authorization","Bearer "+token)
            if(json!=null){
                connection.doOutput=true
                connection.setRequestProperty("Content-Type","application/json")
                connection.outputStream.use{it.write(json.toString().toByteArray())}
            }
            val code=connection.responseCode
            if(code !in 200..299)throw AiFailure(when(code){
                401,403->"授权无效或已过期，请检查密钥或重新登录"
                402,429->"额度不足或调用过于频繁，请稍后重试"
                400,404,405->if(json==null)"接口未提供模型列表，请检查根地址或手动填写模型 ID（HTTP $code）"
                    else "请检查接口、模型或一次性授权码（HTTP $code）"
                else->"服务请求失败（HTTP $code）"
            })
            val body=connection.inputStream.bufferedReader().use{reader->
                val buf=CharArray(4096)
                buildString {
                    while(true){
                        val n=reader.read(buf)
                        if(n<0)break
                        if(length+n>(if(json==null)8*1024*1024 else 262144))throw AiFailure("服务返回数据过大")
                        append(buf,0,n)
                    }
                }
            }
            JSONObject(body)
        }finally{connection.disconnect()}
    }
}

private class Vault(private val app:Application) {
    private val prefs=app.getSharedPreferences("acars_tokens",Context.MODE_PRIVATE)
    private fun key():SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        val alias="k10_acars_api_1"
        return store.getKey(alias,null) as? SecretKey ?:KeyGenerator.getInstance("AES","AndroidKeyStore").run{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    fun present(id:String)=prefs.contains(id)
    fun remove(id:String){prefs.edit().remove(id).apply()}
    fun save(id:String,value:String){
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE,key())
        c.updateAAD(id.toByteArray())
        val b=c.iv+c.doFinal(value.toByteArray())
        prefs.edit().putString(id,Base64.getEncoder().encodeToString(b)).apply()
    }
    fun read(id:String):String{
        val b=Base64.getDecoder().decode(prefs.getString(id,null)?:throw AiFailure("请先配置所选服务的 API Key"))
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,b,0,12))
        c.updateAAD(id.toByteArray())
        return String(c.doFinal(b,12,b.size-12),Charsets.UTF_8)
    }
}

class AcarsInbox(app:Application,private val scope:CoroutineScope){
    internal val flights=FlightLookup(app,scope)
    val blocks=MutableStateFlow<List<AcarsBlock>>(emptyList())
    val enabled=MutableStateFlow(false)
    val hint=MutableStateFlow("")
    val stats=MutableStateFlow(0 to 0)
    fun accept(incoming:List<AcarsBlock>,invalid:Int,gaps:Int){
        if(incoming.isNotEmpty())blocks.value=(incoming.reversed()+blocks.value).take(100)
        stats.value=invalid to gaps
    }
    private val prefs=app.getSharedPreferences("acars_ui",Context.MODE_PRIVATE)
    private val vault=Vault(app)
    val provider=MutableStateFlow(AcarsProvider.entries.find{it.name==prefs.getString("service","")}?:AcarsProvider.OPENAI)
    fun model(p:AcarsProvider)=prefs.getString("model_"+p.name,p.model)?:p.model
    fun base(p:AcarsProvider)=if(p==AcarsProvider.CUSTOM)prefs.getString("base","")?:"" else p.endpoint
    private fun id(p:AcarsProvider)=p.name+"@"+base(p)
    val configured=MutableStateFlow(vault.present(id(provider.value)))
    val responses=MutableStateFlow(prefs.getBoolean("custom_responses",false))
    val inferUnits=MutableStateFlow(prefs.getBoolean("infer_units",true))
    fun setInference(on:Boolean){
        prefs.edit().putBoolean("infer_units",on).apply()
        inferUnits.value=on
    }
    val activeModel=MutableStateFlow(model(provider.value))
    // A draft key is usable before Save. A stored secret may only leave
    // for its original provider and HTTPS base, even during editing.
    internal suspend fun fetchModels(p:AcarsProvider,address:String,draft:String):List<AcarsModel> {
        val root=runCatching{AcarsApi.base(if(p==AcarsProvider.CUSTOM)address else p.endpoint)}.getOrNull()
            ?:throw AiFailure("请填写 HTTPS 根地址，包含版本路径")
        if(draft.any{it.code !in 33..126})throw AiFailure("密钥不能包含空格或换行")
        val identity=p.name+"@"+root
        if(draft.isEmpty() && !vault.present(identity))throw AiFailure(
            if(p==AcarsProvider.ROUTER)"请填写 API Key 或登录 OpenRouter"
            else "请先填写此接口的 API Key，再获取模型")
        return withContext(Dispatchers.IO) {
            val key=draft.ifEmpty{vault.read(identity)}
            AcarsApi.models(p,root,key)
        }
    }
    val busy=MutableStateFlow(false)
    val note=MutableStateFlow("")
    val result=MutableStateFlow<Pair<AcarsAnalysis,String>?>(null)
    private var verifier=""
    private var expires=0L
    val authorizing=MutableStateFlow(false)
    val keyRevision=MutableStateFlow(0)
    internal fun hasKey(p:AcarsProvider,address:String)=runCatching{
        val url=AcarsApi.base(if(p==AcarsProvider.CUSTOM)address else p.endpoint)
        vault.present(p.name+"@"+url)
    }.getOrDefault(false)
    fun save(p:AcarsProvider,address:String,model:String,secret:String,useResponses:Boolean):Boolean{
        if(busy.value)return false
        val url=runCatching{AcarsApi.base(if(p==AcarsProvider.CUSTOM)address else p.endpoint)}.getOrNull()
        if(url==null||model.trim().isBlank()||model.length>256 || model.any{it.isISOControl()}){note.value="请填写 HTTPS 接口根地址和模型名";return false}
        if(secret.any{it.code !in 33..126}){note.value="密钥不能包含空格或换行";return false}
        if(secret.isNotBlank() && runCatching{vault.save(p.name+"@"+url,secret)}.isFailure){
            note.value="系统密钥库不可用，未保存";return false
        }
        if(p==AcarsProvider.CUSTOM && url!=base(p))vault.remove(id(p))
        prefs.edit().putString("model_"+p.name,model.trim()).putString("service",p.name).apply {
            if(p==AcarsProvider.CUSTOM){
                putString("base",url)
                putBoolean("custom_responses",useResponses)
            }
        }.apply()
        provider.value=p
        cancelLogin()
        keyRevision.value++
        if(p==AcarsProvider.CUSTOM){
            responses.value=useResponses
        }
        activeModel.value=model.trim()
        configured.value=vault.present(id(p))
        note.value=if(configured.value)"配置已保存" else "已保存模型，请填写密钥或完成授权"
        return true
    }
    fun cancelLogin(){verifier="";authorizing.value=false}
    fun clearKey(p:AcarsProvider){
        if(busy.value)return
        vault.remove(id(p))
        keyRevision.value++
        if(p==provider.value)configured.value=false
        cancelLogin()
        note.value="已移除本机密钥"
    }
    fun login():String{
        verifier=Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(48).also{SecureRandom().nextBytes(it)})
        expires=SystemClock.elapsedRealtime()+600000
        authorizing.value=true
        note.value="登录并授权后，复制一次性授权码回到这里。请勿输入账号密码。"
        return "https://openrouter.ai/auth?code_challenge="+AcarsApi.challenge(verifier)+"&code_challenge_method=S256&key_label=K10Pro"
    }
    private fun work(task:suspend ()->Unit){
        if(busy.value)return
        busy.value=true;note.value=""
        scope.launch{
            try{task()}
            catch(e:CancellationException){throw e}
            catch(e:AiFailure){note.value=e.reason}
            catch(_:Exception){note.value="无法完成请求，请检查网络、配置和系统密钥库"}
            finally{busy.value=false}
        }
    }
    fun authorize(code:String){
        if(!authorizing.value||code.isBlank()||busy.value)return
        if(SystemClock.elapsedRealtime()>expires){cancelLogin();note.value="授权已过期，请重新登录";return}
        val v=verifier
        work{
            withContext(Dispatchers.IO){
                val body=JSONObject().put("code",code.trim()).put("code_verifier",v).put("code_challenge_method","S256")
                val key=AcarsApi.post("https://openrouter.ai/api/v1/auth/keys",null,body).getString("key")
                check(key.isNotBlank())
                vault.save(id(AcarsProvider.ROUTER),key)
            }
            keyRevision.value++
            if(provider.value==AcarsProvider.ROUTER)configured.value=true
            cancelLogin()
            note.value="OpenRouter 已授权，选择模型并保存后使用"
        }
    }
    fun explain(analysis:AcarsAnalysis){
        val raw=analysis.raw
        val p=provider.value
        if(raw.isBlank()||busy.value)return
        val name=model(p)
        val useResponses=p==AcarsProvider.OPENAI || (p==AcarsProvider.CUSTOM && responses.value)
        val address=base(p)
        val identity=id(p)
        result.value=null
        work{
            val answer=withContext(Dispatchers.IO){
                val path=if(useResponses)"/responses" else "/chat/completions"
                val key=vault.read(identity)
                AcarsApi.answer(AcarsApi.post(AcarsApi.base(address)+path,key,AcarsApi.request(p,name,analysis,useResponses)))
            }
            result.value=analysis to (p.title+" · "+name+"\n"+answer)
        }
    }
}
