package io.github.f0c.k10bleplus.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.f0c.k10bleplus.acars.*

@Composable
private fun FactRows(items:Facts){
    SelectionContainer{
        Column(verticalArrangement=Arrangement.spacedBy(7.dp)){
            for((label,value) in items)Row(Modifier.fillMaxWidth()){
                Text(label,Modifier.weight(.34f),color=Muted,fontSize=13.sp,lineHeight=19.sp)
                Text(value,Modifier.weight(.66f),fontSize=14.sp,lineHeight=20.sp)
            }
        }
    }
}

@Composable
internal fun FlightCard(input:FlightInput,evidence:FlightEvidence?,loading:Boolean,checks:Facts,onQuery:()->Unit){
    var expanded by remember(input.key){mutableStateOf(false)}
    val match=evidence?.match
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("飞机资料与航迹",fontWeight=FontWeight.Bold,color=Accent)
        if(!input.available){
            Text("需要完整机号或航班号。可在「粘贴原文」输入带报头的 RAW。",color=Muted,fontSize=13.sp)
            return@Column
        }
        Text(input.identifiers,fontWeight=FontWeight.Medium)
        if(evidence==null)Text("仅向 ADSBDB 和 adsb.lol 查询机号、航班号及对应的 ICAO 地址，不发送报文正文或手机位置。",
            color=Muted,fontSize=13.sp,lineHeight=19.sp)
        OutlinedButton(onClick=onQuery,enabled=!loading,modifier=Modifier.fillMaxWidth()){
            Text(when{loading->"查询中…";evidence==null->"联网查询飞机资料";else->"重新核对航迹"})
        }
        if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(evidence==null)return@Column
        Text("查询时间 · "+evidence.checkedAt.beijing()+" 北京",fontSize=12.sp,color=Muted)
        if(evidence.rows.isNotEmpty()){
            FactRows(evidence.rows)
            if(evidence.route!=null)Text("航线来自呼号资料，可能与本次飞行实际起降机场不同。",fontSize=12.sp,color=Muted)
            if(evidence.reference!=null)Text("参考油量随油箱配置和密度变化。公开航迹不提供实际余油。",fontSize=12.sp,color=Muted)
        }
        for(note in evidence.notes)Text(note,color=Muted,fontSize=13.sp)
        HorizontalDivider()
        Text(if(match?.matched==true)"航迹匹配" else "航迹未匹配",fontWeight=FontWeight.Bold,
            color=if(match?.matched==true)Accent else MaterialTheme.colorScheme.tertiary)
        input.time?.let{Text((if(input.receivedOnly)"收报" else "报告")+"北京时间 "+it.beijing(),fontSize=13.sp,color=Muted)}
        Text(evidence.match.note,fontSize=13.sp,lineHeight=19.sp)
        if(evidence.trackRows.isNotEmpty()){
            if(!evidence.match.matched){
                TextButton({expanded=!expanded}){Text(if(expanded)"收起参考快照" else "查看未匹配的快照")}
            }
            if(evidence.match.matched || expanded)FactRows(evidence.trackRows)
        }
        if(checks.isNotEmpty()){
            HorizontalDivider()
            Text("单位核对 · 仅作参考",color=Accent,fontWeight=FontWeight.Bold)
            SelectionContainer{
                Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                    for((name,value) in checks){
                        Text(name,fontWeight=FontWeight.Medium,fontSize=14.sp)
                        Text(value,color=Muted,fontSize=13.sp,lineHeight=19.sp)
                    }
                }
            }
        }
        Text("登记与航线 · ADSBDB\nADS-B 航迹 · adsb.lol（ODbL 1.0）",fontSize=12.sp,color=Muted,lineHeight=18.sp)
    }
}
