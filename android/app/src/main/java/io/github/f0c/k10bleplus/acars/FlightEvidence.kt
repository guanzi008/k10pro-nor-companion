package io.github.f0c.k10bleplus.acars

import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

internal typealias Facts = List<Pair<String,String>>
internal fun Double.show(n:Int=1)=String.format(Locale.ROOT,"%."+n+"f",this)
internal fun Long.beijing():String=Instant.ofEpochMilli(this).atOffset(ZoneOffset.ofHours(8))
    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss",Locale.ROOT))

internal data class Geo(val lat:Double,val lon:Double){
    fun km(other:Geo):Double{
        fun radians(v:Double)=Math.toRadians(v)
        val h=sin(radians(lat-other.lat)/2).pow(2)+cos(radians(lat))*cos(radians(other.lat))*
            sin(radians(lon-other.lon)/2).pow(2)
        return 12742*asin(sqrt(h.coerceIn(0.0,1.0)))
    }
    companion object{
        fun of(lat:Double?,lon:Double?)=if(lat!=null && lon!=null && lat in -90.0..90.0 && lon in -180.0..180.0)
            Geo(lat,lon) else null
    }
}

internal data class FlightKey(val raw:String,val received:Long?)
internal data class FlightInput(
    val key:FlightKey, val registration:String?,val flight:String?,val position:Geo?,
    val time:Long?,val receivedOnly:Boolean=false,val warning:String?=null,
    val identityConflict:Boolean=false,val partial:Boolean=false
){
    val available get()=registration!=null || flight!=null
    val identifiers get()=listOfNotNull(registration,flight).joinToString(" · ")
    companion object{
        private val callPattern=Regex("""(?:[A-Z]{3}|[A-Z0-9]{2})\d{1,4}[A-Z]?""")
        private val regPattern=Regex("""[A-Z0-9]{1,3}-[A-Z0-9]{2,5}|[A-Z0-9]{4,7}""")
        private val utc=Regex("""UTC (\d\d):(\d\d)(?::(\d\d))?""")
        fun reg(value:String?):String?{
            val clean=value?.uppercase(Locale.ROOT)?.trim()?.trimStart('.')?:return null
            if(!regPattern.matches(clean) || clean in setOf("UNKNOWN","UNKN","NONE","NULL","NOREG","000000","0000000"))return null
            return if(Regex("""B\d[A-Z0-9]{3,4}""").matches(clean))"B-"+clean.drop(1) else clean
        }
        fun call(value:String?):String?{
            val clean=value?.uppercase(Locale.ROOT)?.trim()?.replace(" ","")?:return null
            return clean.takeIf{callPattern.matches(it) && it.take(2).any(Char::isLetter) && it.any{c->c in '1'..'9'}}
        }
        fun from(key:FlightKey,rows:Facts):FlightInput{
            fun values(vararg names:String)=rows.filter{it.first in names}.map{it.second}.distinct()
            fun one(vararg names:String)=values(*names).singleOrNull()
            val tagged=Regex("""(?:^|[ /,;])(?:REG|REGISTRATION|TAIL)[ :=]+([A-Z0-9-]{4,8})(?=$|[ /,;\s\x03])""")
                .findAll(key.raw.uppercase(Locale.ROOT)).map{it.groupValues[1]}.toList()
            val regs=(values("飞机注册号","正文机号")+tagged).mapNotNull(::reg).distinctBy{it.replace("-","")}
            val flights=values("航班号").mapNotNull(::call).distinct()
            val bodyCall=call(one("正文航班号"))
            val flight=flights.singleOrNull()?:bodyCall?:call(one("航班代码")?.substringBefore(" · "))
            val compact=key.raw.trim().uppercase(Locale.ROOT)
            val singleReg=if('-' in compact || Regex("""B\d[A-Z0-9]{3,4}|N\d{1,5}[A-Z]{0,2}""").matches(compact))reg(compact) else null
            val reg=regs.singleOrNull()?:singleReg
            val stamp=one("报告时刻")?:one("航路点")?.takeIf{"UTC " in it && one("标签 16")?.contains("POSA1")==true}
            val time=runCatching{parseTime(stamp,one("日期UTC","报告日期","日期原值（日月年）"),key.received)}.getOrNull()
            val point=one("位置报告")
            val pos=Geo.of(axis(one("纬度")?:point,true),axis(one("经度")?:point,false))
            val conflict=regs.size>1 || flights.size>1 || one("航班号不一致")!=null ||
                (bodyCall!=null && flight!=null && !FlightRules.possibleAlias(bodyCall,flight))
            val partial=key.raw.contains('\u0017') || one("分块")!=null
            val warning=when{
                conflict->"报头和正文标识不一致"
                partial->"报文尚未收全"
                values("报告时刻").size>1 || values("日期UTC","报告日期").size>1 ->"有多个报告日期或时刻"
                stamp!=null && time==null ->"报告日期或时刻无法确认"
                key.received!=null && time!=null && abs(time-key.received)>300000L ->"报告时刻与收报时间相差超过 5 分钟"
                else -> null
            }
            return FlightInput(key,reg,flight?:if(reg==null)call(compact) else null,pos,time,
                stamp==null && key.received!=null,warning,conflict,partial)
        }
        private fun axis(text:String?,lat:Boolean):Double?{
            val part=text?.split(" · ")?.singleOrNull{it.startsWith(if(lat)"北纬" else "东经")||
                it.startsWith(if(lat)"南纬" else "西经")}?:return null
            // The DMS renderer appends its computed decimal degrees in parentheses.
            val token=Regex("""(\d{1,3}(?:\.\d+)?)°""").findAll(part).lastOrNull()?:return null
            if(('′' in part || '″' in part) && '（' !in part)return null
            return token.groupValues[1].toDouble() * (if(part.first()=='南'||part.first()=='西')-1 else 1)
        }
        private fun parseTime(stamp:String?,date:String?,received:Long?):Long?{
            // Do not anchor manually pasted undated text to today's live flight.
            if(stamp==null)return if(date==null)received else null
            val f=utc.find(stamp)?.groupValues?:return null
            val time=LocalTime.of(f[1].toInt(),f[2].toInt(),f[3].toIntOrNull()?:0)
            val full=Regex("""(\d{4}) 年 (\d{1,2}) 月 (\d{1,2}) 日""").find(stamp+" "+date)?.groupValues
            val local=when{
                full!=null->LocalDate.of(full[1].toInt(),full[2].toInt(),full[3].toInt())
                date!=null && date.matches(Regex("""\d{6}"""))->
                    LocalDate.of(2000+date.takeLast(2).toInt(),date.substring(2,4).toInt(),date.take(2).toInt())
                date!=null && date.matches(Regex("""\d{4}-\d\d-\d\d"""))->LocalDate.parse(date)
                date!=null && date.matches(Regex("""\d\d[A-Z]{3}\d\d"""))->
                    LocalDate.of(2000+date.takeLast(2).toInt(),Month.values().single{it.name.startsWith(date.substring(2,5))},date.take(2).toInt())
                else->{
                    if(received==null)return null
                    val anchor=Instant.ofEpochMilli(received).atOffset(ZoneOffset.UTC).toLocalDate()
                    val day=Regex("""(\d{1,2}) 日 UTC""").find(stamp)?.groupValues?.get(1)?.toInt()
                    val monthDay=Regex("""(\d{1,2}) 月 (\d{1,2}) 日""").matchEntire(date.orEmpty())?.groupValues
                    if(date!=null && monthDay==null)return null
                    listOf(anchor.minusDays(1),anchor,anchor.plusDays(1)).filter{
                        (day==null || day==it.dayOfMonth) && (monthDay==null ||
                            monthDay[1].toInt()==it.monthValue && monthDay[2].toInt()==it.dayOfMonth)
                    }.minByOrNull{abs(it.atTime(time).toInstant(ZoneOffset.UTC).toEpochMilli()-received)}?:return null
                }
            }
            return local.atTime(time).toInstant(ZoneOffset.UTC).toEpochMilli()
        }
    }
}

internal data class Airframe(val registration:String,val hex:String?,val type:String?,val model:String?,
    val maker:String?,val operator:String?,val operatorCode:String?)
internal data class AirRoute(val calls:Set<String>,val origin:String?,val destination:String?,val airline:String?)
internal data class Observation(
    val source:String,val time:Long?,val point:Geo?,val registration:String?,val hex:String?,
    val callsign:String?,val type:String?,val baroFt:Double?,val groundKt:Double?,
    val trueKt:Double?=null,val indicatedKt:Double?=null,val climbFpm:Double?=null,
    val track:Double?=null,val mach:Double?=null,val ground:Boolean=false,val stale:Boolean=false
)
internal data class AircraftRef(val fuelTonnes:Double,val description:String)
internal data class FlightMatch(val matched:Boolean,val note:String)
internal data class FlightEvidence(
    val input:FlightInput,val plane:Airframe?,val route:AirRoute?,val observation:Observation?,
    val checkedAt:Long,val notes:List<String> = emptyList()
){
    val match=FlightRules.match(input,plane,route,observation)
    // The performance table is advisory. Variants, optional tanks and
    // actual fuel density cannot be inferred from an ICAO type alone.
    val reference=if(plane!=null && FlightRules.sameReg(input.registration,plane.registration) &&
        input.warning==null && !identityMismatch())FlightRules.reference(plane.type) else null
    fun identityMismatch()=plane!=null && observation!=null &&
        ((plane.hex!=null && observation.hex!=null && plane.hex!=observation.hex) ||
         (plane.type!=null && observation.type!=null && plane.type!=observation.type) ||
         (observation.registration!=null && !FlightRules.sameReg(plane.registration,observation.registration)))
    val rows:Facts=buildList{
        if(plane!=null || route!=null)add("资料来源" to "ADSBDB · 登记及参考航线")
        plane?.let{
            add("登记机号" to it.registration)
            val info=listOfNotNull(it.maker,it.model,it.type).distinct().joinToString(" · ")
            if(info.isNotEmpty())add("制造商 / 机型" to info)
            it.hex?.let{v->add("ICAO 24 位地址" to v)}
            it.operator?.let{v->add("登记所有人" to v)}
            it.operatorCode?.let{v->add("运营代码" to v)}
        }
        route?.let{
            add("航班与呼号" to it.calls.joinToString(" / "))
            it.airline?.let{v->add("航司资料" to v)}
            it.origin?.let{v->add("参考始发" to v)}
            it.destination?.let{v->add("参考目的" to v)}
        }
        reference?.let{add("机型参考" to it.description)}
    }
    val trackRows:Facts=buildList{
        observation?.let{obs->
            add("数据来源" to obs.source)
            obs.time?.let{add("观测北京时间" to it.beijing())}
            val id=listOfNotNull(obs.registration,obs.callsign,obs.type,obs.hex).joinToString(" · ")
            if(id.isNotBlank())add("观测标识" to id)
            obs.point?.let{add("观测位置" to it.lat.show(4)+"°, "+it.lon.show(4)+"°")}
            if(obs.ground)add("地面状态" to "在地面")
            else obs.baroFt?.let{add("气压高度" to (it*.3048).show()+" 米（"+it.show(0)+" ft）")}
            for((name,v) in listOf("地速" to obs.groundKt,"真空速" to obs.trueKt,"指示空速" to obs.indicatedKt))
                v?.let{add(name to (it*1.852).show()+" 千米/小时（"+it.show()+" kt）")}
            obs.climbFpm?.let{add("气压升降率" to (it*.00508).show()+" 米/秒")}
            obs.track?.let{add("航迹角" to it.show()+"°")}
            obs.mach?.let{add("马赫数" to it.show(3))}
        }
    }
    fun forAi(fields:Facts,infer:Boolean):Facts=buildList{
        add("查询时间（北京）" to checkedAt.beijing())
        add("匹配说明" to match.note)
        if(!input.identityConflict && !input.partial && !identityMismatch())addAll(rows.filter{it.first!="机型参考" || infer})
        if(match.matched){
            input.time?.let{add((if(input.receivedOnly)"手机收报北京时间" else "报告北京时间") to it.beijing())}
            addAll(trackRows)
        }
        if(infer)addAll(FlightRules.checks(this@FlightEvidence,fields))
    }
}
