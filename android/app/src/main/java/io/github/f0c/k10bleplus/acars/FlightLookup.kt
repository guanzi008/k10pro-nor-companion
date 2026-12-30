package io.github.f0c.k10bleplus.acars

import android.app.Application
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.net.URL
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import kotlin.math.abs

private const val DB="https://api.adsbdb.com/v0"
private const val RADAR="https://api.adsb.lol"
private class Quota:IOException()

// Only fixed public endpoints and normalized identifiers are used here.
// No receiver audio, API credentials, raw text or phone GPS goes to these services.
private fun fetchPublic(url:String):JSONObject?{
    val con=URL(url).openConnection() as HttpsURLConnection
    try{
        con.instanceFollowRedirects=false
        con.useCaches=false
        con.connectTimeout=5500
        con.readTimeout=8000
        con.setRequestProperty("Accept","application/json")
        con.setRequestProperty("User-Agent","K10Pro-Companion/Android (+https://github.com/guanzi008/k10pro-nor-companion)")
        when(con.responseCode){
            404,204->return null
            429->throw Quota()
            200->Unit
            else->throw IOException()
        }
        // Trace files can contain gzip data without a Content-Encoding
        // header. Some Android transports have already inflated them.
        val buf=BufferedInputStream(con.inputStream)
        buf.mark(2)
        val zipped=buf.read()==31 && buf.read()==139
        buf.reset()
        val stream=if(zipped)GZIPInputStream(buf) else buf
        return stream.bufferedReader().use{ reader->
            val piece=CharArray(4096)
            val text=StringBuilder()
            while(true){
                val n=reader.read(piece)
                if(n<0)break
                if(text.length+n>4*1024*1024)throw IOException()
                text.append(piece,0,n)
            }
            JSONObject(text.toString())
        }
    }finally{con.disconnect()}
}

internal object FlightParser{
    private fun JSONObject.str(name:String):String?=(opt(name) as? String)?.trim()?.take(100)
        ?.takeIf{it.isNotBlank() && it!="null" && it.none(Char::isISOControl)}
    private fun hex(value:String?)=value?.uppercase()?.takeIf{it.matches(Regex("[0-9A-F]{6}"))}
    private fun type(value:String?)=value?.uppercase()?.takeIf{it.matches(Regex("[0-9A-Z]{2,4}"))}
    private fun Double.valid(min:Double,max:Double)=takeIf{it in min..max}
    private fun JSONObject.v(k:String,min:Double,max:Double)=optDouble(k,Double.NaN).valid(min,max)
    private fun epoch(n:Double):Long?{
        val ms=if(n<1e11)n*1000 else n
        return ms.valid(946684800000.0,4102444800000.0)?.toLong()
    }
    fun aircraft(json:JSONObject,wanted:String):Airframe?{
        val obj=json.optJSONObject("response")?.optJSONObject("aircraft")?:return null
        val reg=FlightInput.reg(obj.str("registration"))?:return null
        if(!FlightRules.sameReg(reg,wanted))return null
        return Airframe(reg,hex(obj.str("mode_s")),type(obj.str("icao_type")),obj.str("type"),
            obj.str("manufacturer"),obj.str("registered_owner"),obj.str("registered_owner_operator_flag_code"))
    }
    fun route(json:JSONObject,wanted:String,airports:Map<String,String>):AirRoute?{
        val obj=json.optJSONObject("response")?.optJSONObject("flightroute")?:return null
        val codes=listOf("callsign","callsign_iata","callsign_icao").mapNotNull{FlightInput.call(obj.str(it))}.toSet()
        if(!FlightRules.matchesCall(wanted,codes))return null
        fun airport(key:String):String?{
            val a=obj.optJSONObject(key)?:return null
            val icao=a.str("icao_code")?.takeIf{it.matches(Regex("[A-Z]{4}"))}
            val iata=a.str("iata_code")?.takeIf{it.matches(Regex("[A-Z]{3}"))}
            return listOfNotNull(airports[icao]?:a.str("name"),icao,iata).joinToString(" · ").ifBlank{null}
        }
        return AirRoute(codes,airport("origin"),airport("destination"),obj.optJSONObject("airline")?.str("name"))
    }
    fun live(json:JSONObject,input:FlightInput,plane:Airframe?,route:AirRoute?,now:Long):Observation?{
        val rows=json.optJSONArray("ac")?:return null
        val timestamp=epoch(json.optDouble("now",Double.NaN))
        val calls=setOfNotNull(input.flight)+(route?.calls?:emptySet())
        val matches=mutableListOf<Observation>()
        for(i in 0 until rows.length()){
            val row=rows.optJSONObject(i)?:continue
            val supplied=row.str("r")
            val reg=FlightInput.reg(supplied)
            if(supplied!=null && reg==null)continue
            val code=hex(row.str("hex"))
            val call=row.str("flight")?.uppercase()
            if(input.registration!=null){
                if(!FlightRules.sameReg(input.registration,reg) &&
                    !(reg==null && code!=null && code==plane?.hex))continue
            }else if(!FlightRules.matchesCall(call,calls))continue
            val seen=row.v("seen",0.0,86400.0)
            val age=row.v("seen_pos",0.0,86400.0)
            val time=timestamp?.let{ms->seen?.let{ms-(it*1000).toLong()}}
            matches+=Observation("adsb.lol · 实时快照",time,Geo.of(row.v("lat",-90.0,90.0),row.v("lon",-180.0,180.0)),
                reg?:plane?.registration,code,call,type(row.str("t")),row.v("alt_baro",-2000.0,80000.0),
                row.v("gs",0.0,1500.0),row.v("tas",0.0,1500.0),row.v("ias",0.0,1200.0),
                row.v("baro_rate",-20000.0,20000.0),row.v("track",0.0,360.0),row.v("mach",0.0,3.0),
                row.str("alt_baro")=="ground",time==null || timestamp>now+30000L || now-time>120000 ||
                    age==null || age>90 || abs(age-(seen?:0.0))>30)
        }
        return matches.singleOrNull()
    }

    fun recent(json:JSONObject,input:FlightInput,plane:Airframe,now:Long):Observation?{
        val start=epoch(json.optDouble("timestamp",Double.NaN))?:return null
        val code=hex(json.str("icao"))?:return null
        val supplied=json.str("r")
        val registration=if(supplied==null)plane.registration else FlightInput.reg(supplied)?:return null
        if(code!=plane.hex || !FlightRules.sameReg(input.registration,registration))return null
        val rows=json.optJSONArray("trace")?:return null
        val target=input.time?:return null
        var best:Observation?=null
        var lastCall:String?=null
        for(i in 0 until rows.length()){
            val row=rows.optJSONArray(i)?:continue
            val offset=row.optDouble(0,Double.NaN).valid(0.0,172800.0)?:continue
            val flags=row.optInt(6,-1)
            if(flags<0)continue
            if(flags and 2 !=0)lastCall=null
            val extra=row.optJSONObject(8)
            extra?.str("flight")?.let{lastCall=it.uppercase()}
            if(flags and 1 !=0)continue
            val at=start+(offset*1000).toLong()
            if(at>now+30000L || abs(at-target)>120000L)continue
            if(best!=null && abs(at-target)>=abs(best.time!!-target))continue
            val point=Geo.of(row.optDouble(1),row.optDouble(2))?:continue
            // Never substitute a geometric altitude/rate for its pressure equivalent.
            best=Observation("adsb.lol · 近期航迹",at,point,registration,code,lastCall,type(json.str("t")),
                if(flags and 8 ==0)row.optDouble(3).valid(-2000.0,80000.0) else null,
                row.optDouble(4).valid(0.0,1500.0),extra?.v("tas",0.0,1500.0),
                row.optDouble(12).valid(0.0,1200.0)?:extra?.v("ias",0.0,1200.0),
                if(flags and 4 ==0)row.optDouble(7).valid(-20000.0,20000.0) else null,
                row.optDouble(5).valid(0.0,360.0),extra?.v("mach",0.0,3.0),row.opt(3)=="ground")
        }
        return best
    }
}

internal class FlightDirectory(private val airports:()->Map<String,String>,
    private val read:(String)->JSONObject?=::fetchPublic,private val clock:()->Long=System::currentTimeMillis){
    private data class Entry(val expires:Long,val json:JSONObject?)
    private val cache=linkedMapOf<String,Entry>()
    private val lock=Mutex()
    private var radarNext=0L
    private val blocked=mutableMapOf<String,Long>()
    private suspend fun lookup(base:String,path:String,ttl:Long):JSONObject?=lock.withLock{
        val uri=base+path
        val now=clock()
        val hit=cache[uri]
        if(hit!=null && hit.expires>now)return@withLock hit.json
        if(now<(blocked[base]?:0L))throw Quota()
        if(base==RADAR){
            delay((radarNext-now).coerceIn(0,1100))
            radarNext=clock()+1050
        }
        currentCoroutineContext().ensureActive()
        val json=try{read(uri)}catch(e:Quota){blocked[base]=clock()+60000;throw e}
        if(ttl>0){
            if(cache.size>=64)cache.remove(cache.keys.first())
            cache[uri]=Entry(clock()+(if(json==null)60000 else ttl),json)
        }
        json
    }
    suspend fun query(input:FlightInput):FlightEvidence=withContext(Dispatchers.IO){
        val notes=mutableListOf<String>()
        suspend fun <T> part(name:String,work:suspend ()->T?):T?=try{
            work()
        }catch(e:CancellationException){throw e}
        catch(_:Quota){notes.add("$name 查询次数受限，稍后再试");null}
        catch(_:Exception){notes.add("$name 暂不可用，保留本地译读");null}
        val plane=input.registration?.let{reg->part("飞机资料"){
            lookup(DB,"/aircraft/$reg",6*3600000L)?.let{FlightParser.aircraft(it,reg)}
        }}
        val route=input.flight?.let{flight->part("航线资料"){
            lookup(DB,"/callsign/$flight",1800000)?.let{FlightParser.route(it,flight,airports())}
        }}
        val byCall=route?.calls?.firstOrNull{it.take(3).all(Char::isLetter)}?:input.flight
        val path=input.registration?.let{"/v2/reg/$it"}?:byCall?.let{"/v2/callsign/$it"}
        val live=path?.let{part("实时航迹"){lookup(RADAR,it,15000)?.let{v->FlightParser.live(v,input,plane,route,clock())}}}
        val trace=if(input.time!=null && input.warning==null && input.position!=null &&
            plane?.hex!=null && !FlightRules.match(input,plane,route,live).matched)
            part("近期航迹"){lookup(RADAR,"/1/trace/recent/"+plane.hex.lowercase(),0)?.let{FlightParser.recent(it,input,plane,clock())}}
        else null
        if(input.registration!=null && plane==null && notes.none{it.startsWith("飞机资料")})notes.add("未查到匹配的机号登记")
        if(input.flight!=null && route==null && notes.none{it.startsWith("航线资料")})notes.add("未查到匹配的航线")
        if(trace==null && live==null && notes.none{it.startsWith("实时航迹")})notes.add("公开接收站暂无匹配记录，可能存在覆盖或时间差")
        FlightEvidence(input,plane,route,trace?:live,clock(),notes)
    }
}

internal class FlightLookup(app:Application,private val scope:CoroutineScope){
    private val names by lazy{
        app.assets.open("installer/airports.mjs").bufferedReader().use{r->
            r.readText().substringAfter('`').substringBefore('`').lineSequence().mapNotNull{
                val parts=it.split(" ",limit=3)
                if(parts.size==3)parts[0] to parts[2] else null
            }.toMap()
        }
    }
    private val directory=FlightDirectory({names})
    private var job:Job?=null
    val pending=MutableStateFlow<FlightKey?>(null)
    val reports=MutableStateFlow<Map<FlightKey,FlightEvidence>>(emptyMap())
    fun start(input:FlightInput){
        if(!input.available || pending.value==input.key)return
        job?.cancel()
        pending.value=input.key
        job=scope.launch(start=CoroutineStart.LAZY){
            try{
                val report=try{directory.query(input)}
                catch(e:CancellationException){throw e}
                catch(_:Exception){
                    FlightEvidence(input,null,null,null,System.currentTimeMillis(),listOf("飞机资料加载失败，请稍后重试"))
                }
                ensureActive()
                val stored=LinkedHashMap(reports.value)
                stored.remove(input.key)
                stored[input.key]=report
                if(stored.size>32)stored.remove(stored.keys.first())
                reports.value=stored
            }finally{if(job===coroutineContext[Job])pending.value=null}
        }
        job?.start()
    }
    fun clear(){job?.cancel();job=null;reports.value=emptyMap();pending.value=null}
}
