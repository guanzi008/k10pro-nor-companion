package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.acars.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class FlightEvidenceTest{
    private val now=Instant.parse("2026-12-31T00:01:02Z").toEpochMilli()
    private val fields=listOf("飞机注册号" to "B919A","航班号" to "MU5101",
        "报告时刻" to "北京 08:01:02（UTC 00:01:02）","纬度" to "北纬31.501°","经度" to "东经120.751°",
        "高度" to "35000（原报未注明单位）","地速" to "430（原报未注明单位）","垂直速度" to "-1000（原报未注明单位）",
        "机载剩余油量" to "26500（原报未注明单位）")
    private val input=FlightInput.from(FlightKey("test",now),fields)
    private val plane=Airframe("B-919A","781EF0","C919","C919","Comac",null,"CES")
    private val route=AirRoute(setOf("MU5101","CES5101"),"上海虹桥","北京首都","中国东方航空")
    private val observation=Observation("test",now+10000,Geo(31.50,120.76),"B-919A","781EF0","CES5101",
        "C919",35025.0,433.0,climbFpm=-1050.0)
    private val report=FlightEvidence(input,plane,route,observation,now+15000)
    @Test fun acceptsIdentityTimeAndPositionTogether(){
        assertEquals("B-919A",input.registration)
        assertEquals("MU5101",input.flight)
        assertEquals(now,input.time)
        assertTrue(report.match.note,report.match.matched)
        val items=FlightRules.checks(report,fields).joinToString()
        for(v in listOf("英尺","10668.0 米","节","796.4 千米/小时","-5.1 米/秒","超过参考容量"))assertTrue(items,v in items)
        assertTrue(report.forAi(fields,true).any{it.first=="观测位置"})
        assertFalse(report.forAi(fields,false).any{it.first=="机型参考" || "若按" in it.second})
    }
    @Test fun neverCompareOtherPlaneOrPosition(){
        for(o in listOf(observation.copy(registration="B-0100"),observation.copy(hex="ABCDEF"),
                observation.copy(callsign="CES5102"),observation.copy(type="A320"),
                observation.copy(time=now-130000),observation.copy(stale=true),observation.copy(ground=true),
                observation.copy(point=null),observation.copy(point=Geo(-31.501,120.751)))){
            val different=report.copy(observation=o)
            assertFalse(different.match.matched)
            assertFalse(different.forAi(fields,true).any{it.first in setOf("观测位置","地速","气压高度") || "ADS-B 约" in it.second})
        }
    }
    @Test fun undatedPastesAndPartialMessages(){
        val manual=FlightInput.from(FlightKey("test",null),fields)
        assertNull(manual.time)
        assertFalse(report.copy(input=manual).match.matched)
        assertFalse(report.copy(input=input.copy(registration=null)).match.matched)
        assertFalse(report.copy(input=input.copy(position=null)).match.matched)
        for(i in listOf(FlightInput.from(FlightKey("partial\u0017",now),fields),
            FlightInput.from(input.key,fields+("正文机号" to "B-0100")),
            FlightInput.from(input.key,fields+("报告时刻" to "UTC 12:34")))){
            val m=report.copy(input=i)
            assertFalse(m.match.matched)
            assertTrue(FlightRules.checks(m,fields).isEmpty())
        }
    }
    @Test fun resolveUtcRolloverAndCalendar(){
        val rows=fields.filter{it.first!="报告时刻"}+("报告时刻" to "北京 次日 07:59:50（UTC 23:59:50）")
        assertEquals(now-72000,FlightInput.from(input.key,rows).time)
        val key=FlightKey("paste",null)
        for(date in listOf("30DEC26","2026-12-30","2026 年 12 月 30 日"))
            assertEquals(now-72000,FlightInput.from(key,rows+("日期UTC" to date)).time)
        assertNull(FlightInput.from(key,rows+("日期UTC" to "31FEB26")).time)
        assertNotNull(FlightInput.from(input.key,rows+("日期UTC" to "28DEC26")).warning)
        assertEquals("2026-12-31 07:59:50",(now-72000).beijing())
    }
    @Test fun normalizeOnlyTransportIdentifiers(){
        assertEquals("3U0123",FlightInput.call("3u 0123"))
        assertEquals("3U123",FlightRules.normalizedCall("3U0123"))
        assertEquals("O3123",FlightRules.normalizedCall("O30123"))
        assertEquals("MU5101",FlightInput.from(FlightKey("MU5101",null),emptyList()).flight)
        assertEquals("B-919A",FlightInput.from(FlightKey("B-919A",null),emptyList()).registration)
        for(s in listOf("../token","N123?","../../","A\nB","UNKNOWN","B-1234#auth","<a>","")){
            assertNull(FlightInput.reg(s));assertNull(FlightInput.call(s))
        }
    }
    @Test fun coordinateForms(){
        val dms=FlightInput.from(input.key,listOf("纬度" to "北纬30°48′04″（30.80111°）","经度" to "西经113°57′43″（113.96194°）"))
        assertEquals(Geo(30.80111,-113.96194),dms.position)
        assertEquals(Geo(-23.6,119.23),FlightInput.from(input.key,listOf("位置报告" to "南纬23.6° · 东经119.23°")).position)
        assertNull(Geo.of(Double.NaN,0.0));assertNull(Geo.of(30.0,181.0))
    }
    @Test fun doNotSubstituteSpeedOrFuel(){
        val noSpeed=report.copy(observation=observation.copy(groundKt=null,indicatedKt=430.0))
        assertFalse(FlightRules.checks(noSpeed,fields).any{"地速" in it.first})
        val cas=listOf("校正空速" to "430（原报未注明单位）")
        assertTrue(FlightRules.checks(noSpeed,cas).isEmpty())
        assertTrue(FlightRules.checks(report,listOf("燃油量" to "1500 升")).isEmpty())
        val old=report.copy(plane=null,observation=null)
        assertTrue(FlightRules.checks(old,fields).isEmpty())
        assertTrue(FlightRules.checks(report,listOf("机载剩余油量" to "015839（原报未注明单位）")).single().second.contains("无法据此区分"))
        assertTrue(FlightRules.checks(report,listOf("高度" to "1200 米（原值 1200 米）")).single().second.contains("保留报文值"))
    }
    @Test fun ambiguousMatchesDoNotSelectAUnit(){
        val low=report.copy(observation=observation.copy(baroFt=120.0,groundKt=8.0))
        val checks=FlightRules.checks(low,listOf("高度" to "10（原报未注明单位）","地速" to "10（原报未注明单位）"))
        assertEquals(2,checks.size)
        assertTrue(checks.all{"无法区分" in it.second})
    }
    @Test fun taggedAndUntaggedIdentifiers(){
        assertEquals("B-919A",FlightInput.from(FlightKey("H1 REG B-919A/FLT MU5101",null),emptyList()).registration)
        assertTrue(FlightInput.from(input.key,fields+("正文航班号" to "CZ5101")).identityConflict)
        assertFalse(FlightInput.from(input.key,fields+("正文航班号" to "CES5101")).identityConflict)
        assertEquals("B-8876",FlightInput.reg(".B-8876"))
        assertEquals("VN-A663",FlightInput.reg("VN-A663"))
    }
    @Test fun typeLimitsAreAdvisory(){
        for(code in listOf("A320","A20N","A21N","B738","C919")){
            val info=FlightRules.reference(code)
            assertNotNull(info)
            assertTrue(info!!.fuelTonnes in 19.0..26.0)
        }
        assertNull(FlightRules.reference("ZZZZ"))
        val warning=report.copy(input=input.copy(warning="日期不确定"))
        assertFalse(warning.match.matched)
        assertTrue(FlightRules.checks(warning,fields).isEmpty())
        assertTrue(FlightRules.checks(report,listOf("机载剩余油量" to "26.500 吨")).single().second.contains("超过"))
    }
}
