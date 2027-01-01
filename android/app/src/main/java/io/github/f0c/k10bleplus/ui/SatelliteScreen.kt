package io.github.f0c.k10bleplus.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.f0c.k10bleplus.sat.Observer
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.f0c.k10bleplus.R
import io.github.f0c.k10bleplus.sat.AmsatStatus
import io.github.f0c.k10bleplus.sat.PassQuality
import io.github.f0c.k10bleplus.sat.SatelliteEngine
import io.github.f0c.k10bleplus.sat.SatellitePass
import io.github.f0c.k10bleplus.sat.SatelliteTracker
import io.github.f0c.k10bleplus.store.RadioViewModel
import io.github.f0c.k10bleplus.ui.theme.K10Blue
import io.github.f0c.k10bleplus.ui.theme.K10Green
import io.github.f0c.k10bleplus.ui.theme.K10Orange
import io.github.f0c.k10bleplus.ui.theme.K10Purple
import io.github.f0c.k10bleplus.ui.theme.K10Red
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SatelliteScreen(vm: RadioViewModel, selectedPass: SatellitePass?, map:(Int)->Unit, select: (SatellitePass?) -> Unit) {
    var filter by remember { mutableStateOf(0) }
    var showFilterDialog by remember { mutableStateOf(false) }

    val passes by vm.upcomingPasses.collectAsState()
    val observer by vm.satelliteObserver.collectAsState()
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val events = LifecycleEventObserver { _,event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshPhoneLocation()
                vm.recomputePasses()
            }
        }
        owner.lifecycle.addObserver(events)
        onDispose { owner.lifecycle.removeObserver(events) }
    }
    val listState = rememberLazyListState()
    val site = observer
    LaunchedEffect(site == null) {
        if (site == null && selectedPass != null) select(null)
    }
    selectedPass?.let { previous ->
        val pass = passes.firstOrNull { it.satellite.noradId == previous.satellite.noradId &&
            kotlin.math.abs(it.tcaMs - previous.tcaMs) < 900_000 } ?: previous
        if (site != null) {
            SatellitePassDetailScreen(vm,pass,site,map) { select(null) }
            return
        }
    }
    val tleUpdating by vm.tleUpdating.collectAsState()
    val hours by vm.satForecastHours.collectAsState()
    val minEl by vm.satMinElevationDeg.collectAsState()
    val satellites by vm.satellites.collectAsState()
    val onlyRunning by vm.tracker.onlyRunning.collectAsState()
    val qualityMap by vm.tracker.quality.collectAsState()
    val capture by vm.tracker.capture.collectAsState()
    val notice by vm.tracker.notice.collectAsState()
    val amsatAll by vm.tracker.amsat.collectAsState()

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }
    val hmFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }

    Scaffold(
        contentWindowInsets = WindowInsets(0,0,0,0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0,0,0,0),
                title = { Text(stringResource(R.string.tab_satellites), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = { showFilterDialog = true }) {
                        Icon(Icons.Filled.FilterList, contentDescription = stringResource(R.string.sat_filter_title))
                    }
                },
                actions = {
                    IconButton(onClick = { vm.refreshSatelliteTles() }, enabled = !tleUpdating) {
                        if (tleUpdating) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.point_update))
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),
                horizontalArrangement=Arrangement.spacedBy(7.dp)){
                listOf(0 to "全部",48274 to "中国空间站",25544 to "ISS",-1 to "业余卫星",-2 to "轨道观测").forEach { (id,title)->
                    FilterChip(selected=filter==id,onClick={filter=id},label={Text(title)})
                }
            }
            if(filter>0 && LocalConfiguration.current.screenHeightDp>=480)TextButton(onClick={map(filter)},modifier=Modifier.padding(horizontal=5.dp)){
                Text(if(filter==48274)"在地图查看天宫轨迹" else "在地图查看 ISS 轨迹")
            }
            if (site == null) {
                RequireLocation(vm)
                return@Column
            }
            // Active / Armed automatic pass capture banner
            capture?.let { cap ->
                val isRecording = cap.phase == SatelliteTracker.CapturePhase.ACTIVE
                val remSec = max(0L, ((if (isRecording) cap.endMs else cap.startMs) - nowMs) / 1000L)
                val badgeColor = if (isRecording && !cap.sat.isFm) K10Red else K10Orange
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = badgeColor.copy(alpha = 0.14f)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            if (isRecording && !cap.sat.isFm) Icons.Filled.FiberManualRecord else Icons.Filled.Schedule,
                            contentDescription = null,
                            tint = badgeColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                if (isRecording && cap.sat.isFm) {
                                    "正在跟频 · ${cap.sat.name}"
                                } else if (isRecording) {
                                    stringResource(R.string.sat_watch_recording, cap.sat.name)
                                } else {
                                    stringResource(R.string.sat_watch_armed, cap.sat.name, formatCountdown(remSec))
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = badgeColor
                            )
                            if (!notice.isNullOrEmpty()) {
                                Text(notice!!, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }
                        }
                        TextButton(onClick = { vm.tracker.disarm() }) {
                            Text(stringResource(R.string.sat_watch_cancel), color = K10Red)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.sat_upcoming_header, hours, minEl.toInt()),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = onlyRunning,
                    onClick = { vm.tracker.setOnlyRunning(!onlyRunning) },
                    label = { Text(stringResource(R.string.sat_amsat_running_only), style = MaterialTheme.typography.labelSmall) }
                )
            }

            val visible = passes.filter { it.losMs > nowMs && when(filter){
                0->true
                -1->!it.satellite.orbitOnly
                -2->it.satellite.orbitOnly
                else->it.satellite.noradId==filter
            } }
            LaunchedEffect(filter){listState.scrollToItem(0)}
            if (visible.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(Modifier.padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(stringResource(when {
                            tleUpdating -> R.string.point_loading
                            satellites.none { (filter<=0 || it.noradId==filter) && SatelliteEngine.isCurrent(it,nowMs) } -> R.string.point_stale
                            else -> R.string.sat_no_passes
                        }), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(enabled=!tleUpdating,onClick=vm::refreshSatelliteTles) {
                            Text(stringResource(R.string.point_update))
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(),state=listState) {
                    item {
                        Surface(modifier=Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=6.dp)
                            .clickable { select(visible.first()) }, shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.secondaryContainer) {
                            Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically,
                                horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Filled.Explore,null,Modifier.size(30.dp),tint=Accent)
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                                    val next=visible.first()
                                    val rise=nowMs<next.aosMs
                                    val seconds=((if(rise) next.aosMs else next.losMs)-nowMs)/1000
                                    Text(next.satellite.shortName+" · "+stringResource(
                                        if(rise) R.string.point_until_rise else R.string.point_until_set,formatCountdown(seconds)),
                                        color=MaterialTheme.colorScheme.onSecondaryContainer,fontWeight=FontWeight.Bold)
                                    Text(stringResource(R.string.point_tips),color=MaterialTheme.colorScheme.onSecondaryContainer,style=MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        SiteLabel(site,Modifier.padding(horizontal=17.dp,vertical=6.dp))
                    }
                    items(visible.take(60), key = { it.id }) { pass ->
                        val modes = satellites.filter { it.noradId == pass.satellite.noradId }
                            .map { if(it.orbitOnly)"轨道观测" else if (it.isSstv) "SSTV" else if (it.mode.contains("APRS", true)) "APRS" else "FM" }
                            .distinct().joinToString(" · ")
                        val q = qualityMap[pass.id]
                        val amsatState = remember(amsatAll, pass.satellite.noradId) {
                            vm.tracker.amsatRows(pass.satellite.noradId).firstOrNull()?.state
                        }
                        val isWatched = capture != null &&
                            capture!!.sat.noradId == pass.satellite.noradId &&
                            kotlin.math.abs(capture!!.aosMs - pass.aosMs) < 120_000L

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { select(pass) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (amsatState != null) {
                                        val dotColor = when (amsatState) {
                                            AmsatStatus.State.ACTIVE -> K10Green
                                            AmsatStatus.State.BEACON -> K10Blue
                                            AmsatStatus.State.CONFLICTING -> K10Orange
                                            AmsatStatus.State.NOT_HEARD -> K10Red
                                        }
                                        Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                                    }
                                    Text(pass.satellite.shortName, fontWeight = FontWeight.SemiBold, maxLines=1, overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f,fill=false))
                                    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant) {
                                        Text(modes, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (isWatched) {
                                        val wc = if (capture?.phase == SatelliteTracker.CapturePhase.ACTIVE) K10Red else K10Orange
                                        Surface(shape = RoundedCornerShape(50), color = wc.copy(alpha = 0.2f)) {
                                            Text(
                                                if (capture?.phase == SatelliteTracker.CapturePhase.ACTIVE) "REC" else stringResource(R.string.point_armed),
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = wc,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    } else if (nowMs in pass.aosMs..pass.losMs) {
                                        Surface(shape = RoundedCornerShape(50), color = K10Green.copy(alpha = 0.2f)) {
                                            Text(stringResource(R.string.point_current), modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall, color = K10Green, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                Text(
                                    "${timeFmt.format(Date(pass.aosMs))} → ${hmFmt.format(Date(pass.losMs))} (${pass.durationSec / 60}m${String.format(Locale.US, "%02d", pass.durationSec % 60)}s)",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    stringResource(R.string.point_max,pass.maxElevationDeg.roundToInt()),
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (pass.maxElevationDeg >= 40) K10Green else K10Blue
                                )
                                if (q != null) {
                                    val qColor = when (q.grade) {
                                        PassQuality.Grade.EXCELLENT -> K10Green
                                        PassQuality.Grade.GOOD -> K10Blue
                                        PassQuality.Grade.FAIR -> K10Orange
                                        PassQuality.Grade.POOR -> Color.Gray
                                    }
                                    Text(
                                        stringResource(R.string.point_grades).split(" ")[q.grade.ordinal],
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = qColor
                                    )
                                } else {
                                    Text(
                                        stringResource(R.string.point_horizon,pass.aosAzimuthDeg.roundToInt()%360),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (showFilterDialog) {
        var tmpHours by remember { mutableStateOf(hours) }
        var tmpEl by remember { mutableStateOf(minEl) }
        var tmpRunning by remember { mutableStateOf(onlyRunning) }
        AlertDialog(
            onDismissRequest = { showFilterDialog = false },
            title = { Text(stringResource(R.string.sat_filter_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.sat_forecast_window))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(12, 24, 48, 72).forEach { h ->
                            FilterChip(selected = tmpHours == h, onClick = { tmpHours = h }, label = { Text("${h}h") })
                        }
                    }
                    Text(stringResource(R.string.sat_min_el))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(5.0, 10.0, 20.0, 30.0).forEach { e ->
                            FilterChip(selected = tmpEl == e, onClick = { tmpEl = e }, label = { Text("${e.toInt()}°") })
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.sat_amsat_running_only), modifier = Modifier.weight(1f))
                        Switch(checked = tmpRunning, onCheckedChange = { tmpRunning = it })
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (tmpRunning != onlyRunning) vm.tracker.setOnlyRunning(tmpRunning)
                    vm.setSatFilter(tmpHours, tmpEl)
                    showFilterDialog = false
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { showFilterDialog = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SatellitePassDetailScreen(vm: RadioViewModel, pass: SatellitePass, site: Observer, map:(Int)->Unit, onBack: () -> Unit) {
    val satellites by vm.satellites.collectAsState()
    val liveReady by vm.liveReady.collectAsState()
    val tracking by vm.tracker.tracking.collectAsState()
    val capture by vm.tracker.capture.collectAsState()
    val offline by vm.offlinePass.collectAsState()
    val offlineNote by vm.offlineNote.collectAsState()
    val busy by vm.isBusy.collectAsState()
    val notice by vm.tracker.notice.collectAsState()

    val channelsForSat = remember(satellites, pass) {
        satellites.filter { it.noradId == pass.satellite.noradId }.ifEmpty { listOf(pass.satellite) }
    }
    var channelId by remember(pass.id) {
        mutableStateOf(capture?.sat?.takeIf { it.noradId == pass.satellite.noradId }?.id ?: pass.satellite.id)
    }
    val selectedSat = channelsForSat.firstOrNull { it.id == channelId } ?: channelsForSat.first()
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(selectedSat) {
        vm.tracker.setTarget(selectedSat)
    }

    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val config = LocalConfiguration.current
    val wide = config.screenWidthDp > config.screenHeightDp
    val view = LocalView.current
    DisposableEffect(view) {
        val old = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = old }
    }
    val leave = onBack
    BackHandler(onBack=leave)
    val look = if (SatelliteEngine.isCurrent(selectedSat,nowMs))
        SatelliteEngine.lookAngle(selectedSat,nowMs,site.lat,site.lon,site.altitude/1000) else null
    val clock = remember { SimpleDateFormat("HH:mm:ss",Locale.US) }
    val isThisWatched = capture != null &&
        capture!!.sat.noradId == pass.satellite.noradId &&
        kotlin.math.abs(capture!!.aosMs - pass.aosMs) < 120_000L

    Scaffold(
        contentWindowInsets = WindowInsets(0,0,0,0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0,0,0,0),
                modifier=if(wide) Modifier.height(48.dp) else Modifier,
                actions = { TextButton(onClick={map(pass.satellite.noradId)}){Text("地图")} },
                title = { Text(pass.satellite.satelliteName, maxLines=1,overflow=TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick=leave) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(androidx.compose.runtime.key(wide) { rememberScrollState() })
                .padding(horizontal=12.dp,vertical=4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (look != null) {
                PointingRadar(pass,look,site,nowMs)
            } else {
                Text(stringResource(R.string.point_stale))
                Button(onClick=vm::refreshSatelliteTles) { Text(stringResource(R.string.point_update)) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=4.dp),
                horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                SiteLabel(site,Modifier.weight(1f))
                if(look!=null) Text(String.format(Locale.US,"%.0f km",look.rangeKm),
                    style=MaterialTheme.typography.labelMedium, color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Surface(shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth().padding(vertical=12.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                    listOf(Triple(R.string.point_start,pass.aosMs,pass.aosAzimuthDeg),
                        Triple(R.string.point_peak,pass.tcaMs,pass.maxElevationDeg),
                        Triple(R.string.point_set,pass.losMs,pass.losAzimuthDeg)).forEach { (name,time,degrees) ->
                        Column(horizontalAlignment=Alignment.CenterHorizontally) {
                            Text(stringResource(name)+" "+degrees.roundToInt()%360+"°",
                                color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)
                            Text(clock.format(Date(time)),fontFamily=FontFamily.Monospace,
                                style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.SemiBold)
                        }
                    }
                }
            }
            if(selectedSat.orbitOnly) {
                Text("轨道观测目标 · 可查看过境时间、方位和仰角",color=Muted)
                Button(onClick={map(selectedSat.noradId)}) {Text("查看地面轨迹")}
                return@Column
            }
            if (channelsForSat.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    channelsForSat.forEach { ch ->
                        FilterChip(selected=selectedSat.id == ch.id, onClick={ channelId=ch.id },
                            enabled=capture?.phase != SatelliteTracker.CapturePhase.ACTIVE,
                            label={ Text(ch.channelLabel,maxLines=1) })
                    }
                }
            }
            if (look != null) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=4.dp),
                    horizontalArrangement=Arrangement.spacedBy(14.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text(String.format(Locale.US,"RX %.5f MHz",look.dopplerDownlinkMHz(selectedSat.downlinkMHz)),
                        fontFamily=FontFamily.Monospace,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.primary)
                    if (selectedSat.isReceiveOnly) Text(stringResource(R.string.point_rx_only),color=K10Purple)
                    else Text(String.format(Locale.US,"TX %.5f MHz",look.dopplerUplinkMHz(selectedSat.uplinkMHz)),
                        fontFamily=FontFamily.Monospace,fontWeight=FontWeight.Bold,color=K10Orange)
                }
            }
            if (selectedSat.isFm || selectedSat.isSstv || offline) {
                Surface(shape=RoundedCornerShape(14.dp), tonalElevation=2.dp) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("手台离线跟频", fontWeight=FontWeight.SemiBold)
                        Text(if(selectedSat.isFm) "同步一次后由手台跟频。过境时按机身 PTT 使用上行和亚音，松开回下行。关机后需重新同步。"
                            else "手台在最高点附近录制最多 168 秒，之后从 SSTV 页取回。关机后需重新同步计划。",
                            style=MaterialTheme.typography.bodySmall)
                        Button(enabled=liveReady && !busy && (offline || (!tracking && capture==null && look!=null && pass.losMs>nowMs)),
                            onClick={ if(offline) vm.stopPass() else vm.syncPass(selectedSat,pass,site) }) {
                            Text(if (offline) "停止手台任务" else "同步计划并启动")
                        }
                        if(offlineNote.isNotBlank()) Text(offlineNote,style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
            // A booking belongs to the selected channel, not just the NORAD ID.
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val watched = if (isThisWatched) capture!!.sat else selectedSat
                    Text(if (watched.isFm) "FM 过境值守" else stringResource(R.string.sat_watch_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (watched.isFm) "提前 30 秒开始跟频，沿用手台静噪。手机停止收音，过境结束 30 秒后恢复原信道。"
                        else stringResource(R.string.sat_watch_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!notice.isNullOrEmpty()) {
                        Text(notice!!, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = K10Blue)
                    }
                    if (isThisWatched) {
                        val active = capture?.phase == SatelliteTracker.CapturePhase.ACTIVE
                        val remSec = max(0L, ((if (active) capture!!.endMs else capture!!.startMs) - nowMs) / 1000L)
                        Text(
                            when {
                                !active -> stringResource(R.string.sat_watch_armed, watched.name, formatCountdown(remSec))
                                watched.isFm -> "正在跟频 · ${watched.name}"
                                else -> stringResource(R.string.sat_watch_recording, watched.name)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (active && !watched.isFm) K10Red else K10Orange
                        )
                        Button(
                            onClick = { vm.tracker.disarm() },
                            colors = ButtonDefaults.buttonColors(containerColor = K10Red),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.sat_watch_cancel))
                        }
                    } else {
                        Button(
                            onClick = { vm.tracker.arm(pass, selectedSat) },
                            enabled = liveReady && !busy && !offline && look != null && capture==null && pass.losMs > nowMs,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(if (selectedSat.isFm) Icons.Filled.Schedule else Icons.Filled.FiberManualRecord, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(when {
                                capture != null -> "请先取消已有预约"
                                selectedSat.isFm -> "预约自动跟频"
                                else -> stringResource(R.string.sat_watch_arm_btn)
                            })
                        }
                    }
                }
            }

            // Live Doppler and receiver controls
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.sat_auto_doppler), fontWeight = FontWeight.Medium)
                            Text(
                                if (selectedSat.isFm) "只调整接收频率，请用手台收听"
                                else stringResource(R.string.sat_auto_doppler_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = tracking,
                            onCheckedChange = { vm.tracker.setTracking(it) },
                            enabled = liveReady && !busy && !offline && look != null && capture?.phase != SatelliteTracker.CapturePhase.ACTIVE
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vm.tracker.tune() },
                            enabled = liveReady && !busy && !offline && look != null && capture?.phase!=SatelliteTracker.CapturePhase.ACTIVE,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.sat_tune_now), maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                vm.tracker.disarm()
                                vm.tracker.setTracking(false)
                            },
                            enabled = capture!=null || tracking || (liveReady && notice!=null),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.stock_restore_radio), maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

internal fun formatCountdown(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

@Composable
private fun SiteLabel(site: Observer,modifier: Modifier=Modifier) {
    Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
        Icon(Icons.Filled.MyLocation,null,Modifier.size(14.dp),tint=MaterialTheme.colorScheme.primary)
        Text(stringResource(if(site.radio) R.string.point_radio else R.string.point_location)+
            String.format(Locale.US,"  %.3f°, %.3f°",site.lat,site.lon),
            style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RequireLocation(vm: RadioViewModel) {
    val context=LocalContext.current
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshPhoneLocation()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Filled.MyLocation,null,Modifier.size(40.dp),tint=MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.point_missing),fontWeight=FontWeight.SemiBold)
        Text(stringResource(R.string.point_missing_help),style=MaterialTheme.typography.bodyMedium)
        Button(onClick={ permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION)) }) { Text(stringResource(R.string.point_locate)) }
        TextButton(onClick={
            val granted = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            context.startActivity(if (granted) Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:" + context.packageName)))
        }) {
            Text(stringResource(R.string.point_settings))
        }
    }
}
