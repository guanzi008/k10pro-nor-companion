package io.github.f0c.k10bleplus.acars

import kotlin.math.abs
import kotlin.math.max

internal object FlightRules {
    // Sources and applicable configurations are listed in the Android README.
    fun reference(type:String?):AircraftRef?=when(type){
        "C919"->AircraftRef(19.560,"中国商飞 C919 航程图示例，最大燃油 19.560 吨")
        "B738"->AircraftRef(20.894,"波音 737-800 标准构型，可用燃油约 20.894 吨")
        "A320"->AircraftRef(24_209*.000785,"空客 A320ceo CFM 标准构型，24,209 升 × 0.785 千克/升 ≈ 19.004 吨")
        "A20N"->AircraftRef(26_730*.000785,"空客 A320neo 标称 26,730 升，按 0.785 千克/升约 20.983 吨")
        "A21N"->AircraftRef(32_940*.000785,"空客 A321neo 标称 32,940 升，按 0.785 千克/升约 25.858 吨")
        else->null
    }
    fun sameReg(a:String?,b:String?):Boolean=a!=null && b!=null && a.replace("-","")==b.replace("-","")
    // Keep a carrier code (including a digit in 3U, 9C or O3) separate
    // from the flight number. Only insignificant numeric padding is removed.
    private val flightCode=Regex("""([A-Z]{3}|[A-Z0-9]{2})(\d{1,4})([A-Z]?)""")
    fun possibleAlias(a:String,b:String):Boolean{
        val left=flightCode.matchEntire(a)?.groupValues?:return false
        val right=flightCode.matchEntire(b)?.groupValues?:return false
        return left[2].toInt()==right[2].toInt() && left[3]==right[3] &&
            (left[1]==right[1] || left[1].length!=right[1].length)
    }
    fun normalizedCall(s:String):String{
        val parts=flightCode.matchEntire(s.trim().uppercase())?.groupValues?:return s.trim().uppercase()
        return parts[1]+parts[2].toInt()+parts[3]
    }
    fun matchesCall(s:String?,calls:Set<String>)=s!=null && calls.any{normalizedCall(it)==normalizedCall(s)}
    fun match(input:FlightInput,plane:Airframe?,route:AirRoute?,obs:Observation?):FlightMatch{
        fun skip(reason:String)=FlightMatch(false,reason+"，不用于单位核对")
        if(input.warning!=null)return skip(input.warning)
        if(obs==null)return skip("没有可用航迹")
        if(input.registration==null)return skip("仅有航班号，不能确认同一架飞机")
        if(!sameReg(input.registration,obs.registration))return skip("机号未匹配")
        if(plane!=null && (!sameReg(plane.registration,input.registration) ||
            (plane.hex!=null && obs.hex!=null && plane.hex!=obs.hex)))return skip("登记资料与观测标识不一致")
        if(plane?.type!=null && obs.type!=null && plane.type!=obs.type)return skip("机型不一致")
        val accepted=setOfNotNull(input.flight)+(route?.calls?:emptySet())
        if(input.flight!=null && obs.callsign!=null && !matchesCall(obs.callsign,accepted) &&
            !sameReg(input.registration,obs.callsign))return skip("航班与观测呼号不一致")
        if(obs.stale || obs.time==null)return skip("观测缺少可靠时间或有效位置")
        if(obs.ground)return skip("观测显示飞机在地面")
        if(input.time==null)return skip("缺少可定位到日期的报告时间")
        if(input.position==null || obs.point==null)return skip("缺少可比对的经纬度")
        val dt=abs(obs.time-input.time)/1000.0
        val km=obs.point.km(input.position)
        val delta="相差 "+dt.show(0)+" 秒、"+km.show()+" 千米"
        // Broad tolerances accommodate rounded times and moving aircraft.
        // Reject impossible displacements even inside the time window.
        if(dt>120 || km>minOf(35.0,5.0+.36*dt))return skip(delta+"，超出匹配范围")
        return FlightMatch(true,"机号一致，"+(if(input.receivedOnly)"按手机收报时刻比对" else "按报告时刻比对")+"，"+delta)
    }

    private val unknown=Regex("""^([+-]?\d{1,7}(?:\.\d{1,4})?)（原报未注明单位）$""")
    private val known=Regex("""^([+-]?\d+(?:\.\d+)?) (米|千米/小时|米/秒|吨)(?:（.*）)?$""")
    fun checks(evidence:FlightEvidence,fields:Facts):Facts=buildList{
        if(evidence.input.warning!=null || evidence.identityMismatch())return@buildList
        val ref=evidence.reference
        val obs=evidence.observation?.takeIf{evidence.match.matched}
        for((name,value) in fields){
            val bare=unknown.matchEntire(value)?.groupValues?.get(1)
            val explicit=known.matchEntire(value)?.groupValues
            val x=(bare?:explicit?.get(1))?.toDoubleOrNull()?:continue
            if(name in listOf("机载剩余油量","余油（推定）","燃油量","预计到达油量")){
                if(ref==null || x<=0)continue
                val cap=ref.fuelTonnes
                if(bare==null){
                    if(explicit?.get(2)=="吨" && x>cap*1.08)
                        add("油量存疑" to "报文换算值超过参考构型油量。核对油箱配置、倍率和原单位。")
                    continue
                }
                val options=when{
                    x>=1000 ->listOf("千克" to x*.001,"磅" to x*.00045359237)
                    bare.contains('.') ->listOf("吨" to x,"千磅" to x*.45359237)
                    else ->listOf("百千克" to x*.1,"百磅" to x*.045359237)
                }
                val large=options.filter{it.second>cap*1.08}
                val candidates=options.joinToString("，"){(unit,weight)->"按"+unit+"为 "+weight.show(3)+" 吨"}
                val note=when(large.size){
                    1->"按"+large.first().first+"换算超过参考容量。另一种解释较合理，仍需核实倍率。"
                    2->"两种换算都超过参考容量，需核对字段、机型配置和倍率。"
                    else->"两种换算均未明显超出参考容量，无法据此区分单位。"
                }
                add("$name $bare" to "$candidates。$note")
                continue
            }
            if(obs==null)continue
            val expected:Double
            val unit:String
            val tolerance:Double
            val choices:List<Pair<String,Double>>
            when(name){
                "高度","报告高度","飞行高度层","高度（推定）"->{
                    expected=(obs.baroFt?:continue)*.3048
                    unit="米"
                    val seconds=abs((obs.time?:continue)-(evidence.input.time?:continue))/1000.0
                    tolerance=180.0+seconds*max(3.0,abs(obs.climbFpm?:0.0)*.00508)
                    choices=buildList{
                        add("米" to x);add("英尺" to x*.3048)
                        if(x in 10.0..600.0 && x%1==0.0)add("百英尺" to x*30.48)
                    }
                }
                "地速","真空速","指示空速"->{
                    expected=(when(name){"地速"->obs.groundKt;"真空速"->obs.trueKt;else->obs.indicatedKt}?:continue)*1.852
                    unit="千米/小时";tolerance=max(25.0,abs(expected)*.08)
                    choices=listOf("千米/小时" to x,"节" to x*1.852)
                }
                "垂直速度"->{
                    expected=(obs.climbFpm?:continue)*.00508
                    unit="米/秒";tolerance=max(1.5,abs(expected)*.25)
                    choices=listOf("米/秒" to x,"英尺/分" to x*.00508)
                }
                else->continue
            }
            if(bare==null && explicit?.get(2)!=unit)continue
            val radar="ADS-B 约 "+expected.show()+" "+unit
            if(bare==null){
                val delta=abs(expected-x)
                add(name+"核对" to radar+"，差 "+delta.show()+" "+unit+
                    (if(delta<=tolerance)"，数值接近。" else "，差异较大。保留报文值，核对时间和测量口径。"))
            }else{
                val near=choices.filter{abs(it.second-expected)<=tolerance}
                val verdict=if(near.size==1 && choices.filter{it!=near.single()}.all{abs(it.second-expected)>tolerance*1.5}){
                    "若按"+near[0].first+"计为 "+near[0].second.show()+" "+unit+"，与观测接近。"
                }else if(near.isEmpty())"候选换算与观测差异较大，保留原值。" else "多个换算值相近，无法区分。"
                add("$name $bare" to "$radar。$verdict")
            }
        }
    }
}
