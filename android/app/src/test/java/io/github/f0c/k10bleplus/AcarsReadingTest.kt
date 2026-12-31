package io.github.f0c.k10bleplus

import io.github.f0c.k10bleplus.acars.AcarsReading
import io.github.f0c.k10bleplus.acars.AcarsSkill
import org.junit.Assert.*
import org.junit.Test

class AcarsReadingTest {
    @Test fun groupedMobileOutput(){
        val sections=AcarsReading.sections("""MU9196 发回位置报告。
            |【航班与位置】
            |航班号：MU9196
            |时间：15:16:30（UTC 07:16:30）
            |位置：北纬 31.175°，东经 112.603°
            |【飞行状态】
            |高度：10,690.6 米（35,074 英尺）
            |【待核对】
            |余油：14000，未标明质量单位。""".trimMargin())
        assertEquals(listOf("摘要","航班与位置","飞行状态","待核对"),sections.map{it.title})
        assertEquals("时间" to "15:16:30（UTC 07:16:30）",sections[1].lines[1])
        assertTrue(AcarsSkill.instruction.contains("【待核对】"))
    }
    @Test fun markdownAndLongProse(){
        val v=AcarsReading.sections("""### 一、航班
            |- **机号**：B-6012
            |**风温**
            || 字段 | 数值 | 备注 |
            || :--- | ---: | --- |
            || TAT | -18 °C | 总温 |
            |位置可读。PD 未提供。""".trimMargin())
        assertEquals("机号" to "B-6012",v[0].lines.single())
        assertEquals("风温",v[1].title)
        assertEquals("TAT" to "-18 °C · 总温",v[1].lines.first())
        assertEquals(3,v[1].lines.size)
        assertTrue(AcarsReading.sections("15:16:30").single().lines.single().first.isEmpty())
    }
    @Test fun oneLineHeadingsAndEnglishTable(){
        val result=AcarsReading.sections("一条位置报。【航班与位置】班号：MU9196【待核对】油量未标单位。保留原值。")
        assertEquals(3,result.size)
        assertEquals(2,result.last().lines.size)
        val table=AcarsReading.sections("Field | Value\n--- | ---\nAltitude | 35,074 ft\nUTC | 07:16:30")
        assertEquals(listOf("Altitude" to "35,074 ft","UTC" to "07:16:30"),table.single().lines)
    }
}
