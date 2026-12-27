package io.github.f0c.k10bleplus.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import io.github.f0c.k10bleplus.sat.SatellitePass
import io.github.f0c.k10bleplus.sat.SatelliteEngine
import org.osmdroid.views.overlay.Polyline
import kotlinx.coroutines.delay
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.f0c.k10bleplus.R
import io.github.f0c.k10bleplus.aprs.AprsIsState
import io.github.f0c.k10bleplus.protocol.AprsDirection
import io.github.f0c.k10bleplus.protocol.AprsPacket
import io.github.f0c.k10bleplus.protocol.AprsPacketType
import io.github.f0c.k10bleplus.store.RadioViewModel
import io.github.f0c.k10bleplus.ui.theme.K10Blue
import io.github.f0c.k10bleplus.ui.theme.K10Green
import io.github.f0c.k10bleplus.ui.theme.K10Orange
import io.github.f0c.k10bleplus.ui.theme.K10Purple
import io.github.f0c.k10bleplus.ui.theme.K10Red
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapAprsScreen(vm: RadioViewModel, target:Int, focusPass:SatellitePass?, choose:(Int)->Unit, pass:(SatellitePass)->Unit) {
    val bleState by vm.ble.state.collectAsState()
    var subTab by remember { mutableIntStateOf(0) }
    val compact=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<480
    val subTabs = listOf(
        stringResource(R.string.aprs_sub_map),
        stringResource(R.string.aprs_sub_monitor),
        stringResource(R.string.aprs_sub_messages),
        "TNC"
    )

    val isBusy by vm.isBusy.collectAsState()
    Scaffold(
        topBar = {
            if(!compact)TopAppBar(
                title = { Text("APRS", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    Row(
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .clip(RoundedCornerShape(50))
                            .clickable { vm.setShowBleSheet(true) }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (bleState.isConnected) K10Green else Color.Gray))
                        Spacer(Modifier.width(4.dp))
                        Text(if(bleState.isUsb)"USB" else if (bleState.isConnected) stringResource(R.string.ble_short_on) else "蓝牙", style = MaterialTheme.typography.labelMedium)
                    }
                },
                actions = {
                    if (bleState.isConnected) {
                        IconButton(onClick = { vm.syncRadioAprsLog() }, enabled = !isBusy) {
                            Icon(Icons.Filled.CloudDownload, contentDescription = stringResource(R.string.aprs_sync_radio_log))
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                subTabs.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = subTab == idx,
                        onClick = { subTab = idx },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = subTabs.size)
                    ) {
                        Text(label, maxLines = 1)
                    }
                }
            }

            when (subTab) {
                0 -> AprsMapBody(vm,target,focusPass,choose,pass)
                1 -> AprsMonitorBody(vm)
                2 -> AprsMessagesBody(vm)
                3 -> AprsTncBody(vm)
            }
        }
    }
}

@Composable
private fun AprsMapBody(vm: RadioViewModel,target:Int,focusPass:SatellitePass?,choose:(Int)->Unit,pass:(SatellitePass)->Unit) {
    val packets by vm.packets.collectAsState()
    val isStations by vm.isStations.collectAsState()
    val maxAgeMin by vm.mapMaxAgeMinutes.collectAsState()
    val phoneLat by vm.phoneLat.collectAsState()
    val phoneLon by vm.phoneLon.collectAsState()
    val isState by vm.aprsIs.state.collectAsState()
    val bleState by vm.ble.state.collectAsState()

    var selectedStation by remember { mutableStateOf<AprsPacket?>(null) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }

    val site by vm.satelliteObserver.collectAsState()
    val catalog by vm.satellites.collectAsState()
    val passes by vm.upcomingPasses.collectAsState()
    val updating by vm.tleUpdating.collectAsState()
    var now by remember {mutableStateOf(System.currentTimeMillis())}
    val selected=catalog.firstOrNull{it.noradId==target}
    LaunchedEffect(target){
        while(target>0){now=System.currentTimeMillis();delay(5000)}
    }
    val current=selected?.takeIf {SatelliteEngine.isCurrent(it,now)}
    val sub=current?.let{SatelliteEngine.subpoint(it,now)}
    val next=focusPass?.takeIf {it.satellite.noradId==target && it.losMs>now}
        ?: passes.firstOrNull{it.satellite.noradId==target && it.losMs>now}
    val track=remember(current,now/60000){
        current?.let{SatelliteEngine.groundTrack(it,now-900000,now+4500000)}.orEmpty()
    }
    val crossing=remember(current,next){
        if(current!=null && next!=null)SatelliteEngine.groundTrack(current,next.aosMs,next.losMs) else emptyList()
    }
    LaunchedEffect(mapViewRef,target,sub!=null) {
        mapViewRef?.controller?.let{controller->
            if(sub!=null){
                controller.setZoom(2.5)
                controller.setCenter(GeoPoint(sub.lat,sub.lon))
            }else if(target==0){
                controller.setZoom(11.0)
                controller.setCenter(GeoPoint(site?.lat?:phoneLat,site?.lon?:phoneLon))
            }
        }
    }
    val cutoff = System.currentTimeMillis() - maxAgeMin * 60_000L
    val merged = remember(isStations, packets, maxAgeMin) {
        val map = LinkedHashMap<String, AprsPacket>()
        isStations.values.filter { it.timestampMs >= cutoff && it.latitude != null && it.longitude != null }
            .forEach { map[it.mapDisplayName] = it }
        packets.filter { it.direction == AprsDirection.RX && it.timestampMs >= cutoff && it.latitude != null && it.longitude != null }
            .forEach { map[it.mapDisplayName] = it }
        map.values.toList()
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=10.dp),
            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            FilterChip(selected=target==0,onClick={choose(0)},label={Text("仅台站")})
            catalog.distinctBy{it.noradId}.sortedBy {if(it.noradId==48274)0 else 1}.forEach { sat ->
                FilterChip(selected=sat.noradId==target,onClick={choose(sat.noradId)},
                    label={Text(if(sat.noradId==48274)"中国空间站" else sat.shortName)})
            }
        }
        if(selected!=null)Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(if(sub!=null)String.format(Locale.US,"%s · %.0f km",selected.shortName,sub.heightKm)
                    else if(updating)"正在更新轨道…" else "轨道数据缺失或过期",fontWeight=FontWeight.SemiBold)
                Text(when{
                    sub==null -> "更新轨道后显示卫星位置"
                    site==null -> "蓝线为轨迹，定位后可计算过境"
                    next==null -> "当前筛选范围内无过境"
                    else -> "橙线 · "+SimpleDateFormat("MM-dd HH:mm",Locale.US).format(Date(next.aosMs))+" 过境"
                },color=Muted,style=MaterialTheme.typography.labelMedium)
            }
            if(next!=null && sub!=null && site!=null)TextButton(onClick={pass(next)}){Text("过境指向")}
            else if(sub==null)TextButton(onClick=vm::refreshSatelliteTles,enabled=!updating){Text("更新轨道")}
            else TextButton(onClick={mapViewRef?.controller?.animateTo(GeoPoint(sub.lat,sub.lon))}){Text("移到卫星")}
        }
    Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                MapView(ctx).apply {
                    // The view can temporarily detach during Compose remeasurement.
                    // Only AndroidView.onRelease owns final disposal.
                    setDestroyMode(false)
                    setTileSource(TileSourceFactory.MAPNIK)
                    setMultiTouchControls(true)
                    controller.setZoom(11.0)
                    controller.setCenter(GeoPoint(phoneLat, phoneLon))
                    mapViewRef = this
                }
            },
            onRelease = { it.onDetach() },
            update = { map ->
                map.overlays.clear()
                for((segments,ink) in listOf(track to 0xff2168d0.toInt(),crossing to 0xffff772a.toInt())){
                    segments.filter { it.size>=2 }.forEach { segment->
                        map.overlays.add(Polyline(map).apply {
                            setPoints(segment.map{GeoPoint(it.lat,it.lon)})
                            outlinePaint.color=ink
                            outlinePaint.strokeWidth=if(segments===crossing)9f else 5f
                        })
                    }
                }
                site?.let { observer->
                    map.overlays.add(Marker(map).apply {
                        position=GeoPoint(observer.lat,observer.lon)
                        title=if(observer.radio)"手台位置" else "手机位置"
                        setAnchor(Marker.ANCHOR_CENTER,Marker.ANCHOR_BOTTOM)
                        setTextIcon(if(observer.radio)"手台" else "本机")
                    })
                }
                merged.forEach { pkt ->
                    val lat = pkt.latitude ?: return@forEach
                    val lon = pkt.longitude ?: return@forEach
                    val marker = Marker(map).apply {
                        position = GeoPoint(lat, lon)
                        title = pkt.mapDisplayName
                        snippet = pkt.mapText
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                        setOnMarkerClickListener { _, _ ->
                            selectedStation = pkt
                            true
                        }
                    }
                    map.overlays.add(marker)
                }
                if(sub!=null){
                    map.overlays.add(Marker(map).apply{
                        position=GeoPoint(sub.lat,sub.lon)
                        title=selected.satelliteName
                        setTextIcon("◆ "+selected.shortName)
                        setOnMarkerClickListener { _, _ -> if(next!=null && site!=null)pass(next);true }
                    })
                }
                map.invalidate()
            }
        )

        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            selectedStation?.let { st ->
                Surface(shape = RoundedCornerShape(14.dp), tonalElevation = 6.dp) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(st.mapDisplayName, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                Text(
                                    if (st.direction == AprsDirection.RX) "RF" else "APRS-IS",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (st.direction == AprsDirection.RX) K10Orange else K10Blue
                                )
                            }
                            if (st.mapText.isNotEmpty()) {
                                Text(st.mapText, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                            }
                            Text(
                                String.format(Locale.US, "%.4f, %.4f", st.latitude ?: 0.0, st.longitude ?: 0.0),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { selectedStation = null }) {
                            Icon(Icons.Filled.Close, contentDescription = "Close")
                        }
                    }
                }
            }

            Text("© OpenStreetMap contributors",Modifier.background(Color(0xda101721),RoundedCornerShape(4.dp)).padding(horizontal=4.dp),style=MaterialTheme.typography.labelSmall,color=Ink)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FloatingActionButton(
                    onClick = {
                        vm.refreshPhoneLocation()
                        mapViewRef?.controller?.animateTo(GeoPoint(site?.lat?:phoneLat,site?.lon?:phoneLon))
                    },
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(Icons.Filled.MyLocation, contentDescription = "Center")
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    tonalElevation = 4.dp,
                    modifier = Modifier.clickable {
                        val center = mapViewRef?.mapCenter
                        vm.connectAprsIs(centerLat = center?.latitude ?: phoneLat, centerLon = center?.longitude ?: phoneLon)
                    }
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (isState == AprsIsState.LOGGED) K10Green else Color.Gray))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (isState == AprsIsState.LOGGED) stringResource(R.string.aprs_is_online, merged.size)
                            else stringResource(R.string.aprs_connect_is),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

            }
        }
    }
}

}

@Composable
private fun AprsMonitorBody(vm: RadioViewModel) {
    val packets by vm.packets.collectAsState()
    var filter by remember { mutableStateOf<AprsPacketType?>(null) }
    val filtered = remember(packets, filter) {
        if (filter == null) packets else packets.filter { it.type == filter }
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Column(Modifier.fillMaxSize()) {
        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                FilterChip(selected = filter == null, onClick = { filter = null }, label = { Text(stringResource(R.string.all)) })
            }
            items(AprsPacketType.entries) { t ->
                FilterChip(selected = filter == t, onClick = { filter = t }, label = { Text(t.label) })
            }
        }

        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.aprs_no_packets), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(filtered, key = { it.id }) { pkt ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            val badgeColor = when (pkt.direction) {
                                AprsDirection.RX -> K10Green
                                AprsDirection.TX -> K10Blue
                                AprsDirection.NET -> K10Purple
                            }
                            Surface(shape = RoundedCornerShape(4.dp), color = badgeColor.copy(alpha = 0.2f)) {
                                Text(
                                    pkt.direction.label,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = badgeColor,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(pkt.source, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(6.dp))
                            Text(pkt.type.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            Text(timeFmt.format(Date(pkt.timestampMs)), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(pkt.tnc2Line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun AprsMessagesBody(vm: RadioViewModel) {
    val packets by vm.packets.collectAsState()
    val messages = remember(packets) { packets.filter { it.type == AprsPacketType.MESSAGE } }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }

    Column(Modifier.fillMaxSize()) {
        if (messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.aprs_no_messages), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(messages, key = { it.id }) { m ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Row(Modifier.fillMaxWidth()) {
                            Text("${m.source} -> ${m.messageTo ?: "?"}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text(timeFmt.format(Date(m.timestampMs)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(m.messageText ?: m.info, style = MaterialTheme.typography.bodyMedium)
                    }
                    HorizontalDivider()
                }
            }
        }

        // The radio refuses 0x02DD: its APRS transmitter is an overlay app
        Text(
            stringResource(R.string.aprs_tx_on_radio),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(14.dp)
        )
    }
}

@Composable
private fun AprsTncBody(vm: RadioViewModel) {
    val bleState by vm.ble.state.collectAsState()
    val isBusy by vm.isBusy.collectAsState()
    val rxCount by vm.tncRxCount.collectAsState()
    val txCount by vm.tncTxCount.collectAsState()
    val igateEnabled by vm.igateEnabled.collectAsState()
    val igateCall by vm.igateCallsign.collectAsState()
    val igateServer by vm.igateServer.collectAsState()
    val isState by vm.aprsIs.state.collectAsState()
    val isVerified by vm.aprsIs.verified.collectAsState()
    val isRx by vm.aprsIs.rxCount.collectAsState()
    val isGated by vm.aprsIs.gatedCount.collectAsState()
    val isErr by vm.aprsIs.lastError.collectAsState()
    val aprsCfg by vm.aprsConfig.collectAsState()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.aprs_rf_frames))
                    Text("RX $rxCount / TX $txCount", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { vm.syncRadioAprsLog() },
                    enabled = bleState.isConnected && !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.aprs_sync_radio_log))
                }
            }
        }

        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("APRS-IS (:14580)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.aprs_igate_toggle), modifier = Modifier.weight(1f))
                    Switch(checked = igateEnabled, onCheckedChange = { vm.setIgateEnabled(it) })
                }
                OutlinedTextField(
                    value = igateCall,
                    onValueChange = { vm.setIgateCallsign(it) },
                    label = { Text(stringResource(R.string.aprs_is_callsign)) },
                    placeholder = { Text(aprsCfg.fullCallsign) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                var loginPasscode by remember { mutableStateOf("") }
                OutlinedTextField(
                    value = loginPasscode,
                    onValueChange = { loginPasscode = it.take(5) },
                    label = { Text("APRS-IS 登录口令（可留空旁听）") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.aprs_is_stats))
                    Text("$isGated / $isRx", fontFamily = FontFamily.Monospace)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Server")
                    Text(
                        if (isState == AprsIsState.LOGGED) "${if (isVerified) "Verified" else "Read-only"} · $igateServer" else isState.name,
                        color = if (isState == AprsIsState.LOGGED) K10Green else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!isErr.isNullOrEmpty()) {
                    Text(isErr!!, style = MaterialTheme.typography.bodySmall, color = K10Red)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { vm.connectAprsIs(loginPasscode) }, modifier = Modifier.weight(1f)) {
                        Text(if (isState == AprsIsState.LOGGED) stringResource(R.string.reconnect) else stringResource(R.string.connect))
                    }
                    if (isState != AprsIsState.OFF) {
                        OutlinedButton(onClick = { vm.aprsIs.disconnect() }) {
                            Text(stringResource(R.string.disconnect), color = K10Red)
                        }
                    }
                }
            }
        }
    }
}
