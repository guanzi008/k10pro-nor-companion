package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.acars.AcarsApi
import io.github.f0c.k10bleplus.acars.AcarsModels
import io.github.f0c.k10bleplus.acars.AcarsProvider
import io.github.f0c.k10bleplus.acars.AcarsSkill
import org.junit.Assert.*
import org.junit.Test

class AcarsSkillTest {
    private fun bare(v:String)="$v（原报未注明单位）"
    private fun read(vararg fields:Pair<String,String>)=
        AcarsSkill.analyse("H1",fields.toList()).estimates.joinToString(" "){it.first+" "+it.second}
    @Test fun knownUnitsAndContinuationAreNotGuessed(){
        val known=listOf("高度" to "6890 米（原值 22605 英尺）","预计到达" to "北京 19:10",
            "余油（推定）" to "7.493 吨（原值 16520 磅）","第 4 项原值" to "07310",
            "燃油量" to "2300 升","气压高度" to "10668 米","航班号" to "EU2773")
        assertEquals("",read(*known.toTypedArray()))
        assertTrue(AcarsSkill.analyse("H1 FOB 12345\u0017",listOf("机载剩余油量" to bare("12345"))).estimates.isEmpty())
        assertEquals("",read("第 4 项原值" to bare("4500"),"机载剩余油量" to bare("-1")))
    }
    @Test fun sameTimeWeightBalanceDisambiguatesPoundsAndKilograms(){
        val a="飞机总重" to "71.500 吨（原值 71500 千克）"
        val b="无燃油重量" to "66.200 吨（原值 66200 千克）"
        val kg=read(a,b,"机载剩余油量" to bare("05300"))
        val lb=read(a,b,"机载剩余油量" to bare("11685"))
        assertTrue(kg.contains("按千克换算为 5.300 吨"))
        assertTrue(lb.contains("按磅换算为 5.300 吨"))
        assertTrue(read(a,b,"机载剩余油量" to "3.000 吨").contains("不符"))
        assertFalse(read("起飞重量" to a.second,b,"机载剩余油量" to bare("5300")).contains("两者接近"))
        assertFalse(read(a,a,b,"机载剩余油量" to bare("5300")).contains("两者接近"))
    }
    @Test fun showAlternativesForUnscaledFuel(){
        val eu=read("余油（推定）" to bare("7.4"))
        assertTrue(eu.contains("7.400 吨")&&eu.contains("3.357 吨")&&eu.contains("待确认"))
        val mu=read("机载剩余油量" to bare("015839"))
        assertTrue(mu.contains("15.839 吨")&&mu.contains("7.184 吨"))
        val flow=read("燃油流量" to bare("2200"))
        assertTrue(flow.contains("2.200 吨/小时")&&flow.contains("0.998 吨/小时"))
    }
    @Test fun verticalSpeedAltitudeWindAndPressure(){
        val s=read("高度" to bare("33081"),"垂直速度" to bare("-1000"),"修正海平面气压" to bare("2992"),
            "风速" to bare("20"))
        for(v in listOf("10083.1 米","-5.1 米/秒","1013.2 百帕","37.0 千米/小时","72.0 千米/小时"))
            assertTrue(s,s.contains(v))
        assertTrue(read("高度" to bare("350")).contains("10668.0 米"))
    }
    @Test fun machAndStaticTemperatureOnlyConstrainTrueAirspeed(){
        val mach="马赫数" to "780"
        val sat="静温" to "-56 摄氏度"
        assertTrue(read(mach,sat,"真空速" to bare("448")).contains("与马赫数和静温估算接近"))
        assertFalse(read(mach,sat,"地速" to bare("448")).contains("与马赫数和静温估算接近"))
        assertFalse(read(mach,"总温" to "-56 摄氏度","真空速" to bare("448")).contains("真空速核对"))
        assertFalse(read(mach,"静温" to bare("-56")).contains("真空速核对"))
    }
    @Test fun modelQueryNeverFollowsRemoteAddresses(){
        val bad="https://unrelated.invalid/redirect"
        assertEquals("https://api.openai.com/v1/models",AcarsModels.endpoint(AcarsProvider.OPENAI,bad,null))
        assertEquals("https://api.deepseek.com/models",AcarsModels.endpoint(AcarsProvider.DEEPSEEK,bad,null))
        assertEquals("https://openrouter.ai/api/v1/models/user",AcarsModels.endpoint(AcarsProvider.ROUTER,bad,null))
        assertEquals("https://example.test/v1/models?after=a%26x%3D1",AcarsModels.endpoint(AcarsProvider.CUSTOM,"https://example.test/v1/","a&x=1"))
        assertTrue(runCatching{AcarsApi.base("http://example.test/v1")}.isFailure)
    }
}
