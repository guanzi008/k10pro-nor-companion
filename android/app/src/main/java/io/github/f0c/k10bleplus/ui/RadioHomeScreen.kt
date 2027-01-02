package io.github.f0c.k10bleplus.ui

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import java.io.File
import io.github.f0c.k10bleplus.R
import io.github.f0c.k10bleplus.audio.AudioRecording
import io.github.f0c.k10bleplus.audio.AudioStreamState
import io.github.f0c.k10bleplus.protocol.AprsDirection
import io.github.f0c.k10bleplus.store.RadioViewModel
import io.github.f0c.k10bleplus.store.VfoLiveState
import io.github.f0c.k10bleplus.ui.theme.K10Blue
import io.github.f0c.k10bleplus.ui.theme.K10Green
import io.github.f0c.k10bleplus.ui.theme.K10Orange
import io.github.f0c.k10bleplus.ui.theme.K10Purple
import io.github.f0c.k10bleplus.ui.theme.K10Red
import io.github.f0c.k10bleplus.ui.theme.K10Teal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadioHomeScreen(vm: RadioViewModel, showMirror: () -> Unit) {
    var showAudioDetail by rememberSaveable { mutableStateOf(false) }
    var showShortwave by remember { mutableStateOf(false) }

    if (showAudioDetail) {
        AudioDetailScreen(vm = vm, onBack = { showAudioDetail = false })
        return
    }

    val bleState by vm.ble.state.collectAsState()
    val banner by vm.statusBanner.collectAsState()
    val settings by vm.stockSettings.collectAsState()
    val vfoA by vm.vfoA.collectAsState()
    val vfoB by vm.vfoB.collectAsState()
    val rssiA by vm.rssiDbmA.collectAsState()
    val rssiB by vm.rssiDbmB.collectAsState()
    val noise by vm.noiseLevel.collectAsState()
    val glitch by vm.glitchLevel.collectAsState()
    val batAdc by vm.batteryAdc.collectAsState()
    val bars by vm.batteryBars.collectAsState()
    val switching by vm.switchingSide.collectAsState()
    val batteryVoltage by vm.batteryVoltage.collectAsState()
    val gps by vm.radioGps.collectAsState()
    val ready by vm.liveReady.collectAsState()
    var tuneSide by remember { mutableStateOf(255) }
    val selectedSide = if (tuneSide == 255) (if (settings.mainVfoB) 1 else 0) else tuneSide
    val selected = if (selectedSide == 1) vfoB else vfoA
    val currentTune = selected?.channel?.takeUnless { it.isEmpty }?.rxFreqMHz
    val isBusy by vm.isBusy.collectAsState()
    val packets by vm.packets.collectAsState()

    val tracking by vm.tracker.tracking.collectAsState()
    val pending by vm.tuner.pending.collectAsState()
    val confirmed by vm.tuner.confirmed.collectAsState()
    val unverified by vm.tuner.unverified.collectAsState()
    val radioTask by vm.offlinePass.collectAsState()
    val canTune = ready && !isBusy && switching == null && !tracking && !radioTask
    var draft by remember(tuneSide, bleState.isConnected, tracking, radioTask) { mutableStateOf<String?>(null) }
    val target = pending ?: unverified ?: confirmed
    val shownMHz = target?.takeIf { it.side == selectedSide }?.hz?.div(1e6) ?: currentTune
    val freqInput = draft ?: shownMHz?.let { String.format(Locale.US, "%.5f", it) }.orEmpty()
    fun stepBase(): Double? {
        val latest = vm.tuner.pending.value ?: vm.tuner.unverified.value ?: vm.tuner.confirmed.value
        return draft?.toDoubleOrNull() ?: latest?.takeIf { it.side == selectedSide }?.hz?.div(1e6) ?: currentTune
    }
    var stepKHz by remember { mutableDoubleStateOf(12.5) }
    var stepMenuExpanded by remember { mutableStateOf(false) }
    val stepOptions = listOf(2.5, 5.0, 6.25, 10.0, 12.5, 25.0, 50.0)

    val stepLabel = if (stepKHz % 1.0 == 0.0) String.format(Locale.US, "%.0f kHz", stepKHz)
    else String.format(Locale.US, "%.2f kHz", stepKHz).replace("0 kHz", " kHz")

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("UV-K10 Pro", fontWeight = FontWeight.SemiBold) },
                actions = {
                    TextButton(onClick={showShortwave=true;vm.readShortwave()},enabled=ready && !isBusy && !radioTask){Text("短波")}
                    androidx.compose.material3.TextButton(onClick=showMirror) { Text("镜像") }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (!banner.isNullOrEmpty()) Text(banner!!,style=MaterialTheme.typography.bodySmall,color=K10Blue)
            if (!bleState.isConnected) Text("请从顶部连接手台",color=K10Orange)

            // 2. Dual-VFO Radio Screen Card
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Status badges + refresh
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = (if (settings.dualWatch) K10Green else Color.Gray).copy(alpha = 0.16f)
                        ) {
                            Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(if (settings.dualWatch) K10Green else Color.Gray))
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    when {
                                        settings.dualWatch && confirmed != null -> "双守听已暂停"
                                        settings.dualWatch -> stringResource(R.string.radio_tdr_on)
                                        else -> stringResource(R.string.radio_tdr_off)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        if (settings.crossBand) {
                            Spacer(Modifier.width(6.dp))
                            Surface(shape = RoundedCornerShape(50), color = K10Orange.copy(alpha = 0.16f)) {
                                Text(
                                    stringResource(R.string.radio_cross_band),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = K10Orange,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = { vm.refreshTelemetry() },
                            enabled = bleState.isConnected
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                        }
                    }

                    // Battery bar
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val cells = bars
                            Row(Modifier.border(1.dp, MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(3.dp))
                                .padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                repeat(5) { cell ->
                                    Box(Modifier.size(4.dp, 10.dp).background(when {
                                        cells == null || cells <= cell -> MaterialTheme.colorScheme.outlineVariant
                                        cells <= 1 -> K10Red
                                        else -> K10Green
                                    }))
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.battery), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                batteryVoltage?.let { String.format(Locale.US, "%.2f V", it) }
                                    ?: bars?.let { "$it / 5" } ?: if (batAdc > 0) "ADC $batAdc" else "-- V",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Spacer(Modifier.weight(1f))
                            if (bleState.isConnected && batAdc > 0) {
                                Text(
                                    "N:$noise G:$glitch",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (!ready && !bleState.isUsb && (vfoA != null || vfoB != null)) {
                        Text(if (vfoA?.frequencyOnly == true) "实时频率 · 等待完整状态" else "已保存频率 · 等待实时同步",
                            style = MaterialTheme.typography.labelSmall)
                    }
                    // VFO A & VFO B
                    for (side in 0..1) {
                        val tag = if (side == 0) "A" else "B"
                        val rssi = if (side == 0) rssiA else rssiB
                        VfoBandRow(tag, settings.mainVfoB == (side == 1), if (side == 0) vfoA else vfoB,
                            rssi, vm.sMeterFromDbm(rssi), stepLabel, switching == side,
                            (ready || (bleState.isUsb && vm.ble.usbPanel && vfoA != null)) && switching == null && !isBusy && !tracking && !radioTask && target == null) {
                            tuneSide = 255
                            vm.selectSide(side)
                        }
                    }
                    gps?.let { fix ->
                        Text(String.format(Locale.US, "GPS %.5f, %.5f%s", fix.latitude, fix.longitude,
                            fix.altitude?.let { " · $it m" }.orEmpty()), style = MaterialTheme.typography.labelSmall)
                    }

                    if (bleState.isUsb && !ready) {
                        Text(stringResource(R.string.usb_features), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        HorizontalDivider()

                        // Live RAM Tune bar
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = freqInput,
                                enabled = canTune,
                                onValueChange = { draft = it },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    val mhz = freqInput.toDoubleOrNull()
                                    if (mhz != null && mhz in 25.0..580.0) {
                                        vm.liveTune(mhz, side = tuneSide)
                                        draft = null
                                    }
                                },
                                enabled = canTune && freqInput.toDoubleOrNull()?.let { it in 25.0..580.0 } == true
                            ) {
                                Text(stringResource(R.string.tune))
                            }
                        }
                        if (ready) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(255 to stringResource(R.string.stock_tune_current), 0 to "A", 1 to "B").forEach { (value, title) ->
                                    FilterChip(enabled = canTune, selected = tuneSide == value, onClick = {
                                        tuneSide = value
                                    }, label = { Text(title) })
                                }
                            }
                        }

                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val base = stepBase() ?: return@OutlinedButton
                                    val next = max(25.0, base - stepKHz / 1000.0)
                                    vm.liveTune(next, step = true, side = tuneSide)
                                    draft = null
                                },
                                enabled = canTune,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("-$stepLabel", maxLines = 1)
                            }

                            Box {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.clickable { stepMenuExpanded = true }
                                ) {
                                    Text(
                                        stepLabel,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                DropdownMenu(expanded = stepMenuExpanded, onDismissRequest = { stepMenuExpanded = false }) {
                                    stepOptions.forEach { s ->
                                        val txt = if (s % 1.0 == 0.0) String.format(Locale.US, "%.0f kHz", s)
                                        else String.format(Locale.US, "%.2f kHz", s).replace("0 kHz", " kHz")
                                        DropdownMenuItem(text = { Text(txt) }, onClick = {
                                            stepKHz = s
                                            stepMenuExpanded = false
                                        })
                                    }
                                }
                            }

                            OutlinedButton(
                                onClick = {
                                    val base = stepBase() ?: return@OutlinedButton
                                    val next = min(580.0, base + stepKHz / 1000.0)
                                    vm.liveTune(next, step = true, side = tuneSide)
                                    draft = null
                                },
                                enabled = canTune,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("+$stepLabel", maxLines = 1)
                            }
                        }
                        // Keep the step keys stationary as confirmation changes.
                        if (radioTask || tracking || target != null) {
                            val text = when {
                                radioTask -> "手台正在独立跟频或录音"
                                pending != null -> "正在核对接收频率…"
                                unverified != null -> "目标频率尚未确认，等待读回"
                                confirmed == null -> "多普勒跟踪 · 等待过境或手台确认"
                                else -> confirmed?.let {
                                    val source = if (tracking) "多普勒跟踪" else "临时接收"
                                    val side = if (it.side == 1) "B" else "A"
                                    "$source · $side " + String.format(Locale.US, "%.5f MHz", it.hz / 1e6)
                                }.orEmpty()
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                TextButton(enabled = !isBusy, onClick = { draft = null; if (radioTask) vm.stopPass() else vm.restoreRadio() }) {
                                    Text(if (radioTask) "停止手台任务" else if (tracking) "停止跟踪" else "恢复信道")
                                }
                            }
                        }
                    }
                }
            }

            // 3. Receive Audio Card
            if (!bleState.isUsb || ready) AudioCard(vm = vm, onOpenDetail = { showAudioDetail = true })

            // 4. Quick Controls Card
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.radio_quick_controls), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { vm.syncTimeAndLocationToRadio() },
                            enabled = bleState.isConnected && !radioTask && !isBusy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.radio_sync_time_gps))
                        }
                        OutlinedButton(
                            onClick = { draft = null; vm.restoreRadio() },
                            enabled = ready && !isBusy && !radioTask,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, tint = K10Red, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.stock_restore_radio))
                        }
                    }
                }
            }

            // 5. APRS / TNC Summary Card
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.radio_tnc_summary), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val latest = packets.firstOrNull { it.direction != AprsDirection.NET }
                    if (latest != null) {
                        Text("${latest.source} (${latest.type.label})", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            latest.tnc2Line,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2
                        )
                    } else {
                        Text(
                            stringResource(R.string.radio_tnc_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
    if (showShortwave) {
        androidx.compose.runtime.DisposableEffect(vm){onDispose { vm.closeShortwave() }}
        ShortwaveDialog(vm) {
            showShortwave = false
        }
    }
}

@Composable
private fun ShortwaveDialog(vm: RadioViewModel, close: () -> Unit) {
    val state by vm.shortwave.collectAsState()
    val banner by vm.statusBanner.collectAsState()
    val tuning by vm.swBusy.collectAsState()
    var frequency by remember { mutableStateOf("7.100") }
    var mode by remember { mutableStateOf(1) }
    var bfo by remember { mutableStateOf("0") }
    var bandwidth by remember { mutableStateOf(255) }
    var agc by remember { mutableStateOf("0") }
    var volume by remember { mutableStateOf("32") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("短波收音 · Si4732") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(when (state?.present) {
                    null -> if(tuning)"正在检测短波芯片…" else "未收到短波状态，请重新检测"
                    false -> "手台未检测到 Si4732"
                    true -> if (state?.active == true) String.format(Locale.US, "%.6f MHz · RSSI %d / SNR %d",
                        state!!.hz / 1e6, state!!.rssi, state!!.snr) else "已就绪 · 声音从手台扬声器播放"
                })
                if (state?.present!=true) {
                    TextButton(onClick=vm::readShortwave,enabled=!tuning){Text("重新检测")}
                }
                if (state?.present == true) {
                    Text("声音由手台扬声器播放。调谐会结束电台收音和临时调频。",style=MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        TextButton(onClick={frequency="7.100";mode=1;bandwidth=255}){Text("7.100 AM")}
                        TextButton(onClick={frequency="14.270";mode=3;bandwidth=255}){Text("14.270 USB")}
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf("AM", "LSB", "USB").forEachIndexed { i, name ->
                            FilterChip(selected = mode == i + 1, label = { Text(name) }, onClick = {
                                mode = i + 1
                                bandwidth = 255
                            })
                        }
                    }
                    OutlinedTextField(frequency, { frequency = it }, label = { Text("频率 MHz") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    if (mode != 1) OutlinedTextField(bfo, { bfo = it }, label = { Text("BFO Hz") }, singleLine = true)
                    var filters by remember { mutableStateOf(false) }
                    val widths = if (mode == 1) listOf("6", "4", "3", "2", "1", "1.8", "2.5") else
                        listOf("1.2", "2.2", "3", "4", "0.5", "1")
                    Box {
                        OutlinedButton(onClick = { filters = true }) {
                            Text(widths.getOrNull(bandwidth)?.let { "$it kHz" } ?: "默认带宽")
                        }
                        DropdownMenu(expanded = filters, onDismissRequest = { filters = false }) {
                            widths.forEachIndexed { i, width ->
                                DropdownMenuItem(text = { Text("$width kHz") }, onClick = { bandwidth = i; filters = false })
                            }
                        }
                    }
                    OutlinedTextField(agc, { agc = it }, label = { Text("增益衰减 0–37") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(volume, { volume = it }, label = { Text("音量 0–63") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                banner?.takeIf { it.startsWith("短波") }?.let { Text(it, color = K10Orange) }
            }
        },
        confirmButton = {
            TextButton(enabled = !tuning && state?.present == true && frequency.toDoubleOrNull()?.isFinite() == true,
                onClick = {
                    vm.tuneShortwave(kotlin.math.round((frequency.toDoubleOrNull() ?: 0.0) * 1e6).toLong(),
                        mode, if (mode == 1) 0 else bfo.toIntOrNull() ?: Int.MAX_VALUE,
                        bandwidth, agc.toIntOrNull() ?: -1, volume.toIntOrNull() ?: -1)
                }) { Text("调谐") }
        },
        dismissButton = { TextButton(onClick = close) { Text("退出") } }
    )
}

@Composable
private fun VfoBandRow(
    bandTag: String,
    isActive: Boolean,
    vfoState: VfoLiveState?,
    rssiDbm: Int?,
    sMeter: Int,
    fallbackStep: String,
    switching: Boolean,
    enabled: Boolean,
    select: () -> Unit
) {
    val ch = vfoState?.channel
    val isVfo = vfoState?.isVfoMode ?: true
    val freqMHz = ch?.takeUnless { it.isEmpty }?.rxFreqMHz
    val modeBadge = if (isVfo) "VFO" else "MR"
    val chTitle = if (ch != null && !isVfo && ch.index >= 0) {
        val num = String.format(Locale.US, "CH-%03d", ch.index + 1)
        if (ch.name.isEmpty()) num else "$num · ${ch.name}"
    } else ""

    val separateName = chTitle.length > 16 || (ch?.name?.any { it.code > 127 } == true && ch.name.length > 5)
    Surface(
        modifier = Modifier.clickable(enabled = enabled, onClickLabel = "切换到 $bandTag", onClick = select),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = if (isActive) BorderStroke(1.5.dp, K10Blue.copy(alpha = 0.55f)) else null
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (switching) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                } else if (isActive) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = K10Blue, modifier = Modifier.size(14.dp))
                }
                Text(
                    bandTag,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = if (isActive) K10Blue else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(6.dp))
                MiniTag(modeBadge, if (isVfo) K10Purple else K10Teal)
                if (chTitle.isNotEmpty() && !separateName) {
                    Spacer(Modifier.width(6.dp))
                    Text(chTitle, modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                if (vfoState?.frequencyOnly != true) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    MiniTag(ch?.txPower?.shortLabel ?: "H", K10Orange)
                    MiniTag(ch?.modulation?.label ?: "FM", K10Blue)
                    MiniTag(ch?.bandwidth?.shortLabel ?: "25k", Color.Gray)
                }
            }

            if (separateName) {
                Text(chTitle, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Text(
                    text = if (freqMHz != null) String.format(Locale.US, "%.5f", freqMHz) else "---.-----",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = if (isActive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(4.dp))
                Text("MHz", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                if (vfoState?.frequencyOnly != true) Column(horizontalAlignment = Alignment.End) {
                    Text(
                        ch?.formattedStep ?: fallbackStep,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (ch != null && (ch.rxCtcssTenths > 0 || ch.txCtcssTenths > 0)) {
                        Text(
                            ch.formattedTone,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(
                    progress = { sMeter / 9f },
                    modifier = Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp)),
                    color = if (sMeter >= 7) K10Green else K10Blue
                )
                Text(
                    text = if (rssiDbm != null) "S$sMeter · $rssiDbm dBm" else "— dBm",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}

@Composable
private fun MiniTag(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(4.dp), color = color.copy(alpha = 0.16f)) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = color
        )
    }
}

@Composable
fun AudioCard(vm: RadioViewModel, onOpenDetail: () -> Unit) {
    val busy by vm.isBusy.collectAsState()
    val wanted by vm.audio.wanted.collectAsState()
    val fmTracking by vm.tracker.fmTracking.collectAsState()
    val offline by vm.offlinePass.collectAsState()
    val monitoring by vm.audio.monitor.collectAsState()
    val recordings by vm.audio.recordings.collectAsState()
    val pictures by vm.audio.pictures.collectAsState()
    val liveInfo by vm.audio.liveInfo.collectAsState()

    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.GraphicEq, contentDescription = null, tint = K10Blue)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.audio_receive_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Switch(checked = wanted, enabled = !busy && !fmTracking && !offline, onCheckedChange = { vm.toggleAudioStream(it) })
            }
            AudioStatusLine(vm)
            if (wanted) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.audio_monitor_speaker), modifier = Modifier.weight(1f))
                    Switch(checked = monitoring, onCheckedChange = vm.audio::setMonitor)
                }
            }
            if (liveInfo.isNotEmpty()) {
                Text(
                    "SSTV · $liveInfo",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = K10Purple,
                    fontWeight = FontWeight.SemiBold
                )
            }
            HorizontalDivider()
            Row(
                Modifier.fillMaxWidth().clickable { onOpenDetail() }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.audio_monitor_record_link), modifier = Modifier.weight(1f))
                val countSummary = if (pictures.isNotEmpty()) {
                    "${stringResource(R.string.audio_rec_count, recordings.size)} · ${stringResource(R.string.audio_sstv_count, pictures.size)}"
                } else {
                    stringResource(R.string.audio_rec_count, recordings.size)
                }
                Text(
                    countSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun AudioStatusLine(vm: RadioViewModel) {
    val fmTracking by vm.tracker.fmTracking.collectAsState()
    val offline by vm.offlinePass.collectAsState()
    if (offline) {
        Text("手台离线任务进行中",style=MaterialTheme.typography.bodySmall,color=Muted)
        return
    }
    if (fmTracking) {
        Text("FM 跟踪中，请使用手台收听", style = MaterialTheme.typography.bodySmall, color = Muted)
        return
    }
    val state by vm.audio.streamState.collectAsState()
    val connection by vm.ble.state.collectAsState()
    val isBoosting by vm.audio.isBoosting.collectAsState()
    val status by vm.audio.status.collectAsState()
    val level by vm.audio.level.collectAsState()
    val recSec by vm.audio.recSeconds.collectAsState()
    val received by vm.audio.framesReceived.collectAsState()
    val lost by vm.audio.framesLost.collectAsState()
    val captureLoss by vm.audio.captureLossMs.collectAsState()
    val played by vm.audio.playedSamples.collectAsState()
    val errors by vm.audio.playbackErrors.collectAsState()
    val boost by vm.audio.boost.collectAsState()
    val hooked by vm.audio.hooked.collectAsState()

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (isBoosting) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.audio_boosting), color = K10Orange, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            when (val s = state) {
                AudioStreamState.Off -> Text(stringResource(R.string.off), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AudioStreamState.Waiting -> Text(if (connection.isConnected) "已连接，等待手台实时状态" else stringResource(R.string.audio_waiting_radio), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AudioStreamState.Starting -> Text(stringResource(R.string.audio_starting), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                is AudioStreamState.Failed -> Text(s.message, style = MaterialTheme.typography.bodySmall, color = K10Red)
                AudioStreamState.On -> {
                    val open = status?.open == true
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (open) K10Green else Color.Gray))
                        Spacer(Modifier.width(8.dp))
                        val signal = status
                        if (open && signal != null) {
                            val rssi = signal.dbm?.let { " · $it dBm" }.orEmpty()
                            Text(
                                "${signal.modName} ${signal.mhzText} MHz$rssi",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace
                            )
                        } else {
                            Text(stringResource(R.string.audio_squelch_closed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.weight(1f))
                        if (recSec != null) {
                            Text(
                                "REC ${formatAudioTime(recSec!!)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = K10Red,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    val norm = ((20.0 * log10(max(level.toDouble(), 1e-5)) + 50.0) / 50.0).toFloat().coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { norm },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = if (open) K10Green else Color.Gray
                    )
                    if (received > 0) {
                        val seconds = played / 8000
                        Text("接收 ${received} 帧 · 丢失 ${lost} 帧" +
                            (if (captureLoss > 0) " · 采样缺失 ≥${captureLoss} ms" else "") +
                            (if (played > 0) " · 监听 ${seconds} 秒" else "") +
                            (if (errors > 0) " · 播放异常 $errors" else ""),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!connection.isUsb && !boost && hooked == false) {
                        Text(stringResource(R.string.audio_stock_speed_hint), style = MaterialTheme.typography.labelSmall, color = K10Orange)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioDetailScreen(vm: RadioViewModel, focusSstv: Boolean = false, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val busy by vm.isBusy.collectAsState()
    val wanted by vm.audio.wanted.collectAsState()
    val fmTracking by vm.tracker.fmTracking.collectAsState()
    val offline by vm.offlinePass.collectAsState()
    val state by vm.audio.streamState.collectAsState()
    val monitor by vm.audio.monitor.collectAsState()
    val record by vm.audio.record.collectAsState()
    val sstv by vm.audio.sstv.collectAsState()
    val boost by vm.audio.boost.collectAsState()
    val isBoosting by vm.audio.isBoosting.collectAsState()
    val hooked by vm.audio.hooked.collectAsState()
    val recordings by vm.audio.recordings.collectAsState()
    val pictures by vm.audio.pictures.collectAsState()
    val liveImage by vm.audio.liveImage.collectAsState()
    val liveInfo by vm.audio.liveInfo.collectAsState()
    val decodingPath by vm.audio.decodingPath.collectAsState()
    val playingPath by vm.audio.playingPath.collectAsState()
    val isPlaying by vm.audio.isPlaying.collectAsState()
    val playTime by vm.audio.playbackTimeSec.collectAsState()
    val playDur by vm.audio.playbackDurationSec.collectAsState()

    val config = LocalConfiguration.current
    val narrow = config.screenWidthDp / config.fontScale < 375
    val gallery = rememberLazyListState()
    var lastPicture by rememberSaveable { mutableStateOf(pictures.firstOrNull()?.name) }
    LaunchedEffect(pictures) {
        val first = pictures.firstOrNull()?.name
        if (first != lastPicture && first != null) gallery.scrollToItem(0)
        lastPicture = first
    }
    val scope = rememberCoroutineScope()
    var pendingDelete by remember {mutableStateOf<String?>(null)}
    pendingDelete?.let{target->
        val allAudio=target=="录音"
        val n=if(allAudio)recordings.size else pictures.size
        AlertDialog(onDismissRequest={pendingDelete=null},
            title={Text("清空"+target+"？")},
            text={Text("将删除本机保存的 "+n+" 项"+target+"，删除后无法恢复。")},
            dismissButton={TextButton(onClick={pendingDelete=null}){Text("取消")}},
            confirmButton={TextButton(enabled=decodingPath==null && n>0,onClick={
                pendingDelete=null
                if(allAudio)vm.audio.deleteAllRecordings() else vm.audio.deleteAllPictures()
            }){Text("确认清空",color=K10Red)}})
    }
    var previewFile by rememberSaveable { mutableStateOf<File?>(null) }
    var exportFile by rememberSaveable { mutableStateOf<File?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val source = exportFile
        exportFile = null
        if (uri != null && source != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    source.inputStream().use { input ->
                        checkNotNull(context.contentResolver.openOutputStream(uri)).use { out ->
                            check(input.copyTo(out) > 0L)
                        }
                    }
                }.isSuccess
            }
            Toast.makeText(context, if (saved) "PNG 已保存" else "保存失败", Toast.LENGTH_SHORT).show()
        }
    }
    var decodeStatusMsg by rememberSaveable { mutableStateOf<String?>(null) }
    val decodeNoneText = stringResource(R.string.audio_sstv_none_found)
    val decodeFoundFmt = stringResource(R.string.audio_sstv_decoded_count)
    val decodeInvalidText = stringResource(R.string.stock_wav_invalid)
    val showDecodeResult: (Int) -> Unit = { count ->
        decodeStatusMsg = when {
            count > 0 -> String.format(Locale.US, decodeFoundFmt, count)
            count == 0 -> decodeNoneText
            count == -2 -> "保存图片失败，请检查剩余空间"
            else -> decodeInvalidText
        }
    }
    val wavPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            decodeStatusMsg = null
            vm.audio.decodeImportedWav(uri, showDecodeResult)
        }
    }
    val dateFmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.US) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (focusSstv) "SSTV 慢扫描电视" else stringResource(R.string.audio_receive_title), maxLines = 1, fontSize = 17.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (!focusSstv && recordings.isNotEmpty()) {
                        IconButton(enabled=decodingPath==null,onClick = { pendingDelete="录音" }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete All", tint = K10Red)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (focusSstv) {
                val note by vm.offlineNote.collectAsState()
                val ready by vm.liveReady.collectAsState()
                if (busy) {
                    val view=androidx.compose.ui.platform.LocalView.current
                    androidx.compose.runtime.DisposableEffect(view) {
                        val old=view.keepScreenOn
                        view.keepScreenOn=true
                        onDispose { view.keepScreenOn=old }
                    }
                }
                Surface(shape = RoundedCornerShape(14.dp), color = Panel) {
                    Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("手台缓存录音",fontWeight=FontWeight.SemiBold)
                        Text("当前频率最多录 168 秒。取回并校验 WAV 后自动清理缓存，传输中断可继续。",style=MaterialTheme.typography.bodySmall,color=Muted)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Button(onClick={if(offline)vm.stopPass() else vm.recordToNor()},enabled=ready && !busy) {
                                Text(if(offline)"停止手台任务" else "手台录制")
                            }
                            OutlinedButton(onClick=vm::receiveNor,enabled=ready && !busy && !offline && decodingPath==null) {Text("取回并解码")}
                        }
                        if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                        if(note.isNotBlank()) Text(note,style=MaterialTheme.typography.bodySmall)
                    }
                }
                Surface(shape = RoundedCornerShape(14.dp), color = Panel) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("实时接收", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                            Switch(checked = wanted && sstv, enabled = !busy && !fmTracking && !offline, onCheckedChange = { on ->
                                if (on) {
                                    vm.sstvStartedStream=!wanted
                                    vm.audio.setSstv(true)
                                    if (!wanted) vm.toggleAudioStream(true)
                                } else {
                                    vm.audio.setSstv(false)
                                    if(vm.sstvStartedStream)vm.toggleAudioStream(false)
                                    vm.sstvStartedStream=false
                                }
                            })
                        }
                        AudioStatusLine(vm)
                        Text(when {
                            offline -> "手台任务进行中。结束后可开启实时接收。"
                            busy -> "正在与手台同步，实时接收已暂停。"
                            fmTracking -> "如需实时收图，请先停止 FM 跟踪。仍可导入 WAV。"
                            wanted && sstv && liveInfo.isNotEmpty() -> liveInfo
                            wanted && sstv && state == AudioStreamState.On -> "等待 SSTV 图像信号"
                            wanted && !sstv -> "收音已开启，打开实时接收可同时解码"
                            else -> "接收时自动识别模式并保存图片，手机可静音。"
                        }, color = Muted, style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            CompactButton("导入 WAV 解码", enabled = !busy && decodingPath == null, primary = true) {
                                wavPicker.launch(arrayOf("audio/wav", "audio/x-wav", "audio/vnd.wave"))
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(if (narrow) "图片 ${pictures.size}\n录音 ${recordings.size}" else "图片 ${pictures.size} · 录音 ${recordings.size}",
                                color = Muted, fontSize = 12.sp, lineHeight = 16.sp)
                        }
                        if (decodingPath != null) Text("正在解码…", color = Accent)
                        decodeStatusMsg?.let { Text(it, color = Accent) }
                    }
                }
            } else {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.audio_receive_title), modifier = Modifier.weight(1f))
                            Switch(checked = wanted, enabled = !busy && !fmTracking && !offline, onCheckedChange = { vm.toggleAudioStream(it) })
                        }
                        AudioStatusLine(vm)
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.audio_monitor_speaker), modifier = Modifier.weight(1f))
                            Switch(checked = monitor, onCheckedChange = { vm.audio.setMonitor(it) }, enabled = state == AudioStreamState.On)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.audio_auto_record), modifier = Modifier.weight(1f))
                            Switch(checked = record, onCheckedChange = { vm.audio.setRecord(it) })
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.audio_sstv_decode))
                                Text(
                                    stringResource(R.string.audio_sstv_decode_sub),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = sstv, enabled = !busy && !offline && !fmTracking, onCheckedChange = { vm.audio.setSstv(it) })
                        }
                    }
                }

            }

            val saveIssue by vm.audio.sstvNotice.collectAsState()
            if (saveIssue != null) TextButton(onClick = vm.audio::clearSstvNotice) {
                Text(saveIssue.orEmpty(), color = K10Red)
            }
            // Live SSTV progressive preview
            liveImage?.let { bmp ->
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.audio_sstv_live), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(liveInfo, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = K10Purple)
                        }
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Live SSTV",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / max(1, bmp.height).toFloat()).clip(RoundedCornerShape(8.dp)).background(Color.Black)
                        )
                    }
                }
            }

            // Decoded SSTV gallery
            if (pictures.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${stringResource(R.string.audio_sstv_pictures_section)} (${pictures.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(enabled=decodingPath==null,onClick = { pendingDelete="SSTV 图片" }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete all SSTV", tint = K10Red, modifier = Modifier.size(18.dp))
                    }
                }
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                    LazyRow(
                        state = gallery,
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(pictures, key = { it.absolutePath }) { picFile ->
                            val thumb = remember(picFile.absolutePath, picFile.lastModified()) {
                                BitmapFactory.decodeFile(picFile.absolutePath)?.asImageBitmap()
                            }
                            Column(
                                modifier = Modifier.width(140.dp).clickable { previewFile = picFile },
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (thumb != null) {
                                    Image(
                                        bitmap = thumb,
                                        contentDescription = picFile.nameWithoutExtension,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxWidth().height(105.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black)
                                    )
                                }
                                Text(
                                    picFile.nameWithoutExtension.removePrefix("SSTV_"),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // Recordings list
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.audio_recordings_section), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                if (!focusSstv) TextButton(
                    enabled = decodingPath == null,
                    onClick = { wavPicker.launch(arrayOf("audio/wav", "audio/x-wav", "audio/vnd.wave")) }
                ) {
                    Text(stringResource(R.string.stock_wav_import))
                }
            }
            if (focusSstv && recordings.isNotEmpty()) {
                Text("选择录音可重新解码 SSTV。", color = Muted, fontSize = 12.sp)
            } else if (!focusSstv) {
                decodeStatusMsg?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = K10Purple) }
            }
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (recordings.isEmpty()) {
                        Text(
                            stringResource(R.string.audio_no_recordings),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(8.dp)
                        )
                    } else {
                        recordings.forEachIndexed { idx, rec ->
                            val isActive = playingPath == rec.file.absolutePath
                            val isDecoding = decodingPath == rec.file.absolutePath
                            val actions: @Composable () -> Unit = {
                                TextButton(
                                    onClick = {
                                        decodeStatusMsg = null
                                        vm.audio.decodeSstvFromRecording(rec, showDecodeResult)
                                    },
                                    enabled = decodingPath == null
                                ) {
                                    if (isDecoding) {
                                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Filled.ImageSearch, contentDescription = stringResource(R.string.audio_sstv_decode_wav), tint = K10Purple, modifier = Modifier.size(18.dp))
                                        if (focusSstv) Text(" 解码",fontSize=13.sp,color=K10Purple)
                                    }
                                }
                                IconButton(onClick = {
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", rec.file)
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "audio/wav"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, rec.title))
                                }) {
                                    Icon(Icons.Filled.Share, contentDescription = "Share", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { vm.audio.deleteRecording(rec.file) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = K10Red, modifier = Modifier.size(18.dp))
                                }
                            }
                            Column {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { vm.audio.togglePlay(rec) }) {
                                        Icon(
                                            if (isActive && isPlaying) Icons.Filled.PauseCircle else Icons.Filled.PlayCircle,
                                            contentDescription = "Play",
                                            tint = K10Blue,
                                            modifier = Modifier.size(30.dp)
                                        )
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(rec.title, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, maxLines = 1)
                                        Text(
                                            "${dateFmt.format(Date(rec.dateMs))} · ${formatAudioTime(rec.durationSec)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (!narrow && !focusSstv) actions()
                                }
                                if (narrow || focusSstv) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                                        verticalAlignment = Alignment.CenterVertically) { actions() }
                                }
                                if (isActive) {
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(formatAudioTime(playTime), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                                        Slider(
                                            value = playTime.toFloat().coerceIn(0f, max(0.1f, playDur.toFloat())),
                                            onValueChange = { vm.audio.seekPlayback(it.toDouble()) },
                                            valueRange = 0f..max(0.1f, playDur.toFloat()),
                                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                                        )
                                        Text(formatAudioTime(playDur), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                                        IconButton(onClick = { vm.audio.stopPlaying() }, modifier = Modifier.size(28.dp)) {
                                            Icon(Icons.Filled.Stop, contentDescription = "Stop", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                            if (idx < recordings.lastIndex) HorizontalDivider()
                        }
                    }
                }
            }

            if (!focusSstv && !vm.ble.state.collectAsState().value.isUsb) Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.audio_ble_boost), fontWeight = FontWeight.Medium)
                            val subtitle = when {
                                isBoosting -> stringResource(R.string.audio_boosting) to K10Orange
                                hooked == true -> stringResource(R.string.audio_boost_active) to K10Green
                                hooked == false -> stringResource(R.string.audio_boost_inactive) to K10Orange
                                else -> null
                            }
                            if (subtitle != null) {
                                Text(subtitle.first, style = MaterialTheme.typography.labelSmall, color = subtitle.second)
                            }
                        }
                        Switch(checked = boost, onCheckedChange = { vm.setAudioBoost(it) })
                    }
                    Text(
                        stringResource(R.string.audio_boost_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    // Full-screen SSTV image preview dialog
    previewFile?.let { file ->
        val bmp = remember(file.absolutePath) { BitmapFactory.decodeFile(file.absolutePath) }
        Dialog(onDismissRequest = { previewFile = null }) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            file.nameWithoutExtension.removePrefix("SSTV_"),
                            style = MaterialTheme.typography.titleSmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                        IconButton(onClick = { previewFile = null }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "Close")
                        }
                    }
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = file.nameWithoutExtension,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / max(1, bmp.height).toFloat()).clip(RoundedCornerShape(8.dp)).background(Color.Black)
                        )
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = exportFile == null,
                        onClick = {
                            exportFile = file
                            export.launch(file.name)
                        }
                    ) { Text("保存 PNG") }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "image/png"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, file.name))
                            },
                            modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal=6.dp)
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.share))
                        }
                        OutlinedButton(
                            onClick = {
                                vm.audio.deletePicture(file)
                                previewFile = null
                            }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal=6.dp)
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null, tint = K10Red, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.delete), color = K10Red)
                        }
                    }
                }
            }
        }
    }
}

private fun formatAudioTime(sec: Double): String {
    return String.format(Locale.US, "%.1fs", sec.coerceAtLeast(0.0))
}
