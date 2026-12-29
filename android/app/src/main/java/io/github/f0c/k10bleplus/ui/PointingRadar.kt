// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource as label
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.f0c.k10bleplus.R
import io.github.f0c.k10bleplus.sat.*
import java.util.Locale
import kotlin.math.*

private val Night:Color @Composable get() = if(DarkUi)Color(0xff091c31) else Color(0xffeaf3ff)
private val Guide:Color @Composable get() = if(DarkUi)Color(0xff61e0ff) else Color(0xff006284)
private val Target:Color @Composable get() = if(DarkUi)Color(0xffffc65b) else Color(0xff914100)
private val Locked:Color @Composable get() = if(DarkUi)Color(0xff64e9aa) else Color(0xff006539)
private val Mist:Color @Composable get() = if(DarkUi)Color(0xffb5cae1) else Color(0xff385577)

@Composable
private fun rememberDirection(site: Observer, mount: Mount): PhoneDirection {
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    // Tiny GPS fluctuations do not warrant restarting the fusion sensor.
    val cell = (site.lat*100).roundToInt() to (site.lon*100).roundToInt()
    var reading by remember(mount,cell) { mutableStateOf(PhoneDirection()) }
    DisposableEffect(view,owner,cell,mount) {
        val sensor = DirectionSensor(view,mount,site) { reading = it }
        val events = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> sensor.start()
                Lifecycle.Event.ON_PAUSE -> sensor.stop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(events)
        onDispose {
            owner.lifecycle.removeObserver(events)
            sensor.stop()
        }
    }
    return reading
}

@Composable
internal fun PointingRadar(pass: SatellitePass, look: SatelliteLookAngle, observer: Observer, now: Long) {
    var cameraAxis by rememberSaveable { mutableStateOf(false) }
    var follow by rememberSaveable { mutableStateOf(true) }
    val direction = rememberDirection(observer,if (cameraAxis) Mount.REAR else Mount.SCREEN_TOP)
    val phone = direction.point
    val phase = passPhase(pass,now,look.elevationDeg)
    val goal = when (phase) {
        PassPhase.RISE -> SkyPoint(pass.aosAzimuthDeg,0.0)
        PassPhase.LIVE -> SkyPoint(look.azimuthDeg,look.elevationDeg)
        PassPhase.ENDED -> null
    }
    val delta = if (phone != null && goal != null) aim(phone,goal) else null
    val aligned = delta?.aligned == true && direction.health == CompassHealth.READY
    val accent = if (aligned) Locked else Target
    val phaseName = label(when (phase) {
        PassPhase.RISE -> R.string.point_rise
        PassPhase.LIVE -> R.string.point_live
        PassPhase.ENDED -> R.string.point_ended
    })
    val remaining = (if (phase == PassPhase.RISE) pass.aosMs else pass.losMs) - now
    val timer = if (phase == PassPhase.ENDED) "" else label(
        if (phase == PassPhase.RISE) R.string.point_until_rise else R.string.point_until_set,
        formatCountdown(max(0,remaining/1000)))
    val heading = if (follow) phone?.azDeg ?: 0.0 else 0.0
    val help = when {
        goal == null -> label(R.string.point_over)
        direction.health == CompassHealth.UNAVAILABLE -> label(R.string.point_unavailable)
        phone == null || delta == null -> label(R.string.point_wait)
        aligned -> label(if (phase==PassPhase.LIVE) R.string.point_aligned else R.string.point_ready)
        else -> {
            val horizontal = if (abs(phone.elDeg) > 88 && goal.elDeg < 84) null
                else if (goal.elDeg > 88 || abs(delta.turn) < 2) null
                else label(if (delta.turn < 0) R.string.point_left else R.string.point_right,abs(delta.turn).roundToInt())
            val vertical = if (abs(delta.tilt) < 2) null
                else label(if (delta.tilt < 0) R.string.point_down else R.string.point_up,abs(delta.tilt).roundToInt())
            listOfNotNull(horizontal,vertical).joinToString("   ").ifBlank { label(R.string.point_calibrate_short) }
        }
    }
    val phoneText = phone?.let { angles(it) } ?: "—"
    val goalText = goal?.let { angles(it) } ?: "—"
    val description = label(if (phase == PassPhase.RISE) R.string.point_rising else R.string.point_target)+" "+goalText+", "+label(R.string.point_phone)+" "+phoneText
    val config = LocalConfiguration.current
    val wide = config.screenWidthDp > config.screenHeightDp
    val plotSize = (config.screenHeightDp - 446).coerceIn(198,318).dp
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(if (phase == PassPhase.LIVE) Locked else Target,CircleShape))
            Spacer(Modifier.width(7.dp))
            Column(Modifier.weight(1f)) {
                Text(phaseName, fontSize=15.sp, fontWeight=FontWeight.Bold)
                if (timer.isNotEmpty()) Text(timer, color=Mist, fontSize=12.sp)
            }
            TextButton(onClick={ follow = !follow },enabled=phone != null) {
                Icon(Icons.Filled.Explore,null,Modifier.size(18.dp),tint=Guide)
                Spacer(Modifier.width(5.dp))
                Text(label(if (phone != null && follow) R.string.point_follow else R.string.point_north),color=Guide)
            }
        }
    }
    val instructions: @Composable () -> Unit = {
        val goalLabel = label(if (phase == PassPhase.RISE) R.string.point_rising else R.string.point_target)
        val phoneLabel = label(R.string.point_phone)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top=2.dp,bottom=10.dp)) {
            if (maxWidth.value / config.fontScale < 288) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf(Triple(goalLabel, goalText, Target), Triple(phoneLabel, phoneText, Guide))
                        .forEach { (name, value, tint) ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(name, Modifier.weight(1f), color=tint, fontSize=12.sp, lineHeight=16.sp)
                                Text(value, color=Ink, fontFamily=FontFamily.Monospace,
                                    fontSize=15.sp, fontWeight=FontWeight.Bold)
                            }
                        }
                }
            } else {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    AngleReadout(goalLabel,goalText,Target,Modifier.weight(1f))
                    Box(Modifier.width(1.dp).height(32.dp).background(Mist.copy(alpha=0.25f)))
                    AngleReadout(phoneLabel,phoneText,Guide,Modifier.weight(1f))
                }
            }
        }
        Surface(shape=RoundedCornerShape(12.dp),color=accent.copy(alpha=0.12f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=10.dp),
                horizontalArrangement=Arrangement.spacedBy(7.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(Icons.Filled.GpsFixed,null,Modifier.size(19.dp),tint=accent)
                Text(help,Modifier.weight(1f),color=accent,fontSize=16.sp,fontWeight=FontWeight.Bold)
                delta?.let { Text(label(R.string.point_error,it.error),color=Ink,fontSize=13.sp) }
            }
        }
        if (direction.health == CompassHealth.CALIBRATE)
            Text(label(R.string.point_calibrate),color=Target,fontSize=12.sp,modifier=Modifier.padding(top=6.dp))
        Row(Modifier.fillMaxWidth().padding(top=8.dp), verticalAlignment=Alignment.CenterVertically) {
            Text(label(if (cameraAxis) R.string.point_rear_help else R.string.point_top_help),
                Modifier.weight(1f),color=Mist,fontSize=12.sp,lineHeight=17.sp)
            Spacer(Modifier.width(6.dp))
            TextButton(onClick={cameraAxis=!cameraAxis}, contentPadding=PaddingValues(horizontal=6.dp)) {
                Text(label(if (cameraAxis) R.string.point_use_top else R.string.point_use_rear),color=Guide,fontSize=13.sp)
            }
        }
    }
    Surface(shape=RoundedCornerShape(22.dp), color=Night, contentColor=Ink) {
        if (wide) {
            Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(14.dp,Alignment.CenterHorizontally)) {
                Box(Modifier.width((config.screenHeightDp-131).coerceIn(176,318).dp)) {
                    RadarPlot(pass.trackPoints,phone,goal,heading,aligned,description)
                }
                Column(Modifier.weight(1f).widthIn(max=440.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    header()
                    instructions()
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=12.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                header()
                Box(Modifier.width(plotSize)) {
                    RadarPlot(pass.trackPoints,phone,goal,heading,aligned,description)
                }
                instructions()
            }
        }
    }
}

private fun angles(point: SkyPoint) = String.format(Locale.US,"%03d° / %d°",
    point.azDeg.roundToInt() % 360,point.elDeg.roundToInt())

@Composable
private fun AngleReadout(name: String,value: String,tint: Color,modifier: Modifier) {
    Column(modifier,horizontalAlignment=Alignment.CenterHorizontally) {
        Text(name, color=tint,fontSize=12.sp,fontWeight=FontWeight.Medium)
        Text(value,color=Ink,fontFamily=FontFamily.Monospace,fontWeight=FontWeight.Bold,fontSize=18.sp)
    }
}

@Composable
private fun RadarPlot(track: List<SkyPoint>,phone: SkyPoint?,goal: SkyPoint?,heading: Double,
                      aligned: Boolean,description: String) {
    val compass = label(R.string.point_cardinals).split(" ")
    val ink = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER } }
    val dark=DarkUi
    val mist=Mist
    val guide=Guide
    val target=Target
    val night=Night
    val locked=Locked
    val north=if(dark)Color(0xffff8d82) else Color(0xffaa2028)
    val trackColor=if(dark)Color(0xff91afff) else Color(0xff1c56af)
    val pointer=Ink
    Canvas(Modifier.widthIn(max=318.dp).fillMaxWidth().aspectRatio(1f)
        .semantics { contentDescription = description }) {
        val origin=center
        val radius = size.minDimension/2 - 25.dp.toPx()
        fun at(az: Double,fraction: Float): Offset {
            val angle = Math.toRadians(az-heading)
            return origin+Offset(sin(angle).toFloat(),-cos(angle).toFloat())*(radius*fraction)
        }
        fun project(pos: SkyPoint) = at(pos.azDeg, (1-pos.elDeg.coerceIn(0.0,90.0)/90).toFloat())
        fun textAt(pos: Offset,text: String,color: Color,dp: Float,strong: Boolean=false) {
            ink.textSize=dp*density
            ink.isFakeBoldText=strong
            ink.color=color.toArgb()
            drawContext.canvas.nativeCanvas.drawText(text,pos.x,pos.y-(ink.ascent()+ink.descent())*0.5f,ink)
        }
        val grid=if(dark)Color(0xff355069) else Color(0xffb1c9de)
        drawCircle(Brush.radialGradient(if(dark) listOf(Color(0xff193c56),Color(0xff0d263e)) else listOf(Color.White,Color(0xffdcecff)),origin,radius),radius,origin)
        for (k in 0..11) drawLine(grid.copy(alpha=0.55f),origin,at(k*30.0,1f),0.7.dp.toPx())
        for (i in 1..3) drawCircle(if (i==3) mist.copy(alpha=0.55f) else grid,
            radius*i/3,origin,style=Stroke(1.dp.toPx()))
        for (k in 0 until 72) drawLine(if (k%6==0) mist else grid, at(k*5.0,1f),
            at(k*5.0,if(k%6==0) 0.94f else 0.973f),1.dp.toPx())
        for (i in 0..3) {
            val az = i*90.0
            val nearSight = phone != null && abs(turnAngle(phone.azDeg,az)) < 10
            textAt(at(az,1+(if(nearSight) 19.dp else 13.dp).toPx()/radius),compass[i],
                if(i==0) north else mist,12f,true)
        }
        for (i in 1..2) {
            val pos=at(heading+55,i/3f)
            val crowded = listOfNotNull(phone,goal).any { (project(it)-pos).getDistance()<25.dp.toPx() }
            if (!crowded) textAt(pos,(90-i*30).toString()+"°",mist.copy(alpha=0.87f),10f)
        }
        drawLine(mist,origin-Offset(4.dp.toPx(),0f),origin+Offset(4.dp.toPx(),0f),1.dp.toPx())
        drawLine(mist,origin-Offset(0f,4.dp.toPx()),origin+Offset(0f,4.dp.toPx()),1.dp.toPx())
        if (track.size>1) {
            val points=track.map(::project)
            val path=Path().apply {
                moveTo(points.first().x,points.first().y)
                points.drop(1).forEach { lineTo(it.x,it.y) }
            }
            drawPath(path,trackColor,style=Stroke(width=2.dp.toPx(),cap=StrokeCap.Round))
            drawCircle(locked,3.8.dp.toPx(),points.first())
            drawCircle(north,3.8.dp.toPx(),points.last())
            val k=points.size*2/3
            val d=points[k]-points[k-1]
            if (d.getDistance()>0.001f) {
                val unit=d/d.getDistance()
                val wing=Offset(-unit.y,unit.x)*4.dp.toPx()
                val back=points[k]-unit*7.dp.toPx()
                for (w in listOf(wing,-wing)) drawLine(pointer,back+w,points[k],1.7.dp.toPx(),StrokeCap.Round)
            }
        }
        if (phone != null) {
            val p=project(phone)
            val tint=if(aligned) locked else guide
            val edge=at(phone.azDeg,1f)
            drawLine(tint.copy(alpha=0.4f),origin,edge,1.4.dp.toPx())
            drawLine(tint,at(phone.azDeg,0.92f),edge,3.dp.toPx(),StrokeCap.Round)
            drawCircle(tint,10.dp.toPx(),p,style=Stroke(2.dp.toPx()))
            for (i in 0..3) {
                val vec=(at(heading+i*90,1f)-origin)/radius
                drawLine(tint,p+vec*7.dp.toPx(),p+vec*14.dp.toPx(),1.8.dp.toPx(),StrokeCap.Round)
            }
        }
        if (goal != null) {
            val p=project(goal)
            drawCircle(target.copy(alpha=0.3f),9.dp.toPx(),p)
            drawCircle(night,6.dp.toPx(),p)
            drawCircle(target,4.7.dp.toPx(),p)
        }
    }
}
