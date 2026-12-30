package io.github.f0c.k10bleplus.acars

import java.net.URLEncoder
import org.json.JSONObject

internal data class AcarsModel(val id:String,val name:String,val textCandidate:Boolean)

internal object AcarsModels {
    // Never follow a URL returned by a provider. Only a cursor is accepted.
    fun endpoint(provider:AcarsProvider,address:String,after:String?):String {
        val base=AcarsApi.base(if(provider==AcarsProvider.CUSTOM) address else provider.endpoint)
        val path=if(provider==AcarsProvider.ROUTER)"/models/user" else "/models"
        val query=if(after==null)"" else "?after="+URLEncoder.encode(after,"UTF-8")
        return base+path+query
    }

    private val specialized=Regex("""(?:^|[-/:])(embedding|embed|whisper|tts|transcribe|moderation|realtime|dall-e|image|sora|audio)(?:[-/:]|$)""",RegexOption.IGNORE_CASE)

    private fun supportsText(v:JSONObject,id:String):Boolean{
        val source=v.optJSONObject("architecture")?:v
        for(key in listOf("input_modalities","output_modalities")){
            val types=source.optJSONArray(key)?:continue
            if(types.length()>0 && (0 until types.length()).none{types.optString(it)=="text"})return false
        }
        // Some providers only return IDs. These are hints for the text
        // filter, never an assertion that a particular endpoint will work.
        return !specialized.containsMatchIn(id)
    }

    fun collect(page:(String?)->JSONObject):List<AcarsModel>{
        val models=linkedMapOf<String,AcarsModel>()
        val cursors=mutableSetOf<String>()
        var cursor:String?=null
        do {
            val result=page(cursor)
            val rows=result.optJSONArray("data")?:result.optJSONArray("models")
                ?:throw AiFailure("接口没有返回模型列表，可手动填写模型 ID")
            var last=""
            for(i in 0 until rows.length()){
                val item=rows.opt(i)
                val obj=item as? JSONObject
                val id=when(item){
                    is String->item
                    is JSONObject->listOf("id","model","name").firstNotNullOfOrNull{
                        (item.opt(it) as? String)?.takeIf(String::isNotBlank)
                    }.orEmpty()
                    else->""
                }.trim()
                if(id.isBlank() || id.length>256 || id.any{it.isISOControl()})continue
                last=id
                val label=(obj?.opt("name") as? String)?.trim()?.take(120).orEmpty()
                models.putIfAbsent(id,AcarsModel(id,label, supportsText(obj?:JSONObject(),id)))
                if(models.size>10000)throw AiFailure("模型列表过长，请手动填写模型 ID")
            }
            if(!result.optBoolean("has_more",false))break
            cursor=(result.opt("last_id") as? String)?.takeIf(String::isNotBlank)?:last
            if(cursor.isEmpty() || cursor.length>512 || !cursors.add(cursor) || cursors.size>=50)
                throw AiFailure("模型分页响应异常，请重试或手动填写")
        }while(true)
        if(models.isEmpty())throw AiFailure("未找到模型，请检查账号权限或手动填写")
        return models.values.sortedWith(compareByDescending<AcarsModel>{it.textCandidate}.thenBy{it.id})
    }
}
