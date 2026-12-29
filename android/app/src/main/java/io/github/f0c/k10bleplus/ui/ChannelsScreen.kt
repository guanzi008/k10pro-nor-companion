package io.github.f0c.k10bleplus.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.f0c.k10bleplus.R
import io.github.f0c.k10bleplus.protocol.K10Bandwidth
import io.github.f0c.k10bleplus.protocol.K10Channel
import io.github.f0c.k10bleplus.protocol.K10MemoryMap
import io.github.f0c.k10bleplus.protocol.K10Modulation
import io.github.f0c.k10bleplus.protocol.K10OffsetDirection
import io.github.f0c.k10bleplus.protocol.K10TxPower
import io.github.f0c.k10bleplus.store.RadioViewModel
import io.github.f0c.k10bleplus.ui.theme.K10Blue
import io.github.f0c.k10bleplus.ui.theme.K10Orange
import io.github.f0c.k10bleplus.ui.theme.K10Red
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelsScreen(vm: RadioViewModel) {
    val context = LocalContext.current
    val bleState by vm.ble.state.collectAsState()
    val isBusy by vm.isBusy.collectAsState()
    val progress by vm.progress.collectAsState()
    val banner by vm.statusBanner.collectAsState()
    val channels by vm.channels.collectAsState()
    val scanLimit by vm.channelScanLimit.collectAsState()
    val dirty by vm.pendingChannels.collectAsState()
    var confirmRead by remember{mutableStateOf(false)}
    if(confirmRead)AlertDialog(onDismissRequest={confirmRead=false},title={Text("重新读取信道？")},
        text={Text("当前有 "+dirty+" 个信道未写入，重新读取将放弃这些修改。")},
        confirmButton={TextButton(onClick={confirmRead=false;vm.readChannels()}){Text("重新读取")}},
        dismissButton={TextButton(onClick={confirmRead=false}){Text("取消")}})

    var searchText by remember { mutableStateOf("") }
    var showEmpty by remember { mutableStateOf(false) }
    var editingChannel by remember { mutableStateOf<K10Channel?>(null) }

    val csvExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            try {
                checkNotNull(context.contentResolver.openOutputStream(uri)).use { out ->
                    out.write(vm.exportChannelsCsv().toByteArray())
                }
                vm.appendLog("信道 CSV 已导出")
                android.widget.Toast.makeText(context,"信道已导出",android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                android.widget.Toast.makeText(context,"导出失败，请重新选择保存位置",android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    val displayed = remember(channels, searchText, showEmpty) {
        channels.filter { ch ->
            if (!showEmpty && ch.isEmpty) return@filter false
            if (searchText.isBlank()) return@filter true
            val q = searchText.lowercase(Locale.US)
            ch.name.lowercase(Locale.US).contains(q) ||
                ch.formattedRxFreq.lowercase(Locale.US).contains(q) ||
                "${ch.index + 1}".contains(q)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tab_channels), fontWeight = FontWeight.SemiBold) },
                actions = {
                    val nextIdx = channels.firstOrNull { it.isEmpty }?.index ?: channels.size
                    IconButton(
                        enabled = !isBusy && nextIdx < K10MemoryMap.MAX_CHANNELS,
                        onClick = { editingChannel = K10Channel.empty(nextIdx) }
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Add Channel")
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (isBusy || banner != null) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    if (isBusy) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(banner ?: "...", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = searchText,
                            onValueChange = { searchText = it },
                            placeholder = { Text(stringResource(R.string.ch_search_hint)) },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (!bleState.isConnected) {
                                    Text(stringResource(R.string.ch_offline_hint), style = MaterialTheme.typography.bodySmall, color = K10Orange)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedButton(
                                        onClick = { if(dirty>0)confirmRead=true else vm.readChannels() },
                                        contentPadding = PaddingValues(horizontal=5.dp),
                                        enabled = bleState.isConnected && !isBusy,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Filled.Download, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.ch_read_radio), maxLines = 1)
                                    }
                                    Button(
                                        onClick = { vm.writeAllChannels() },
                                        contentPadding = PaddingValues(horizontal=5.dp),
                                        enabled = bleState.isConnected && !isBusy && dirty>0,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Filled.Upload, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.ch_write_radio), maxLines = 1)
                                    }
                                }

                                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    listOf(64, 128, 256, K10MemoryMap.MAX_CHANNELS).forEach { limit ->
                                        FilterChip(
                                            selected = scanLimit == limit,
                                            enabled=!isBusy, onClick = { vm.setChannelScanLimit(limit) },
                                            label = { Text("$limit") }
                                        )
                                    }
                                }

                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(R.string.ch_show_empty), modifier = Modifier.weight(1f))
                                    Switch(checked = showEmpty, onCheckedChange = { showEmpty = it })
                                }

                                OutlinedButton(
                                    onClick = { csvExporter.launch("k10_channels.csv") },
                                    enabled = channels.isNotEmpty(),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(stringResource(R.string.ch_export_csv))
                                }
                            }
                        }

                        if(dirty>0)Text("有 "+dirty+" 个信道待写入",color=K10Orange,style=MaterialTheme.typography.bodySmall)
                        if(displayed.any{!it.isEmpty})ChannelBands(displayed){if(!isBusy)editingChannel=it}
                        Text(
                            stringResource(R.string.ch_list_header, displayed.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (displayed.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.ch_empty_list),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                } else {
                    items(displayed, key = { it.index }) { ch ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled=!isBusy) { editingChannel = ch }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                String.format(Locale.US, "%03d", ch.index + 1),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(36.dp)
                            )
                            Column(Modifier.weight(1f)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(ch.name.ifEmpty { "CH-${ch.index + 1}" }, modifier = Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold)
                                    if (!ch.isEmpty) {
                                        Surface(shape = RoundedCornerShape(4.dp), color = K10Blue.copy(alpha = 0.16f)) {
                                            Text(ch.txPower.label, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall, color = K10Blue)
                                        }
                                        if (ch.txLock) {
                                            Surface(shape = RoundedCornerShape(4.dp), color = K10Red.copy(alpha = 0.16f)) {
                                                Text("TXL", modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall, color = K10Red)
                                            }
                                        }
                                    }
                                }
                                Text(ch.formattedRxFreq, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!ch.isEmpty) {
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(ch.formattedTone, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("${ch.modulation.label} · ${ch.bandwidth.shortLabel}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    editingChannel?.let { ch ->
        ChannelEditorDialog(
            channel = ch,
            onDismiss = { editingChannel = null },
            onSave = { updated ->
                vm.saveChannelLocally(updated)
                editingChannel = null
            }
        )
    }
}

@Composable
private fun ChannelEditorDialog(
    channel: K10Channel,
    onDismiss: () -> Unit,
    onSave: (K10Channel) -> Unit
) {
    var name by remember { mutableStateOf(channel.name) }
    var rxText by remember { mutableStateOf(if (channel.isEmpty) "438.50000" else String.format(Locale.US, "%.5f", channel.rxFreqMHz)) }
    var offText by remember { mutableStateOf(String.format(Locale.US, "%.5f", channel.txOffsetMHz)) }
    var rxTone by remember { mutableStateOf(if (channel.rxCtcssTenths > 0) String.format(Locale.US, "%.1f", channel.rxCtcssTenths / 10.0) else "") }
    var txTone by remember { mutableStateOf(if (channel.txCtcssTenths > 0) String.format(Locale.US, "%.1f", channel.txCtcssTenths / 10.0) else "") }
    var offsetDir by remember { mutableStateOf(channel.offsetDir) }
    var txPower by remember { mutableStateOf(channel.txPower) }
    var bandwidth by remember { mutableStateOf(channel.bandwidth) }
    var modulation by remember { mutableStateOf(channel.modulation) }
    var busyLock by remember { mutableStateOf(channel.busyLock) }
    var aprs by remember { mutableStateOf(channel.aprs) }
    var inputError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(String.format(Locale.US, "CH-%03d", channel.index + 1)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it; inputError = null }, label = { Text("频道名称（16 字节，最多 8 个汉字）") }, singleLine = true)
                OutlinedTextField(
                    value = rxText, onValueChange = { rxText = it }, label = { Text("RX Freq (MHz)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    K10OffsetDirection.entries.forEach { d ->
                        FilterChip(selected = offsetDir == d, onClick = { offsetDir = d }, label = { Text(d.label) })
                    }
                }
                if (offsetDir != K10OffsetDirection.NONE) {
                    OutlinedTextField(
                        value = offText, onValueChange = { offText = it }, label = { Text("Offset (MHz)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = rxTone, onValueChange = { rxTone = it }, label = { Text(if (channel.rxDcsType != 0) "RX DCS (0 = off)" else "RX CTCSS") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = txTone, onValueChange = { txTone = it }, label = { Text(if (channel.txDcsType != 0) "TX DCS (0 = off)" else "TX CTCSS") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    K10TxPower.entries.forEach { p ->
                        FilterChip(selected = txPower == p, onClick = { txPower = p }, label = { Text(p.label) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    K10Modulation.entries.forEach { m ->
                        FilterChip(selected = modulation == m, onClick = { modulation = m }, label = { Text(m.label) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    K10Bandwidth.entries.forEach { b ->
                        FilterChip(selected = bandwidth == b, onClick = { bandwidth = b }, label = { Text(b.shortLabel) })
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("BCL", modifier = Modifier.weight(1f))
                    Switch(checked = busyLock, onCheckedChange = { busyLock = it })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("APRS 接收", modifier = Modifier.weight(1f))
                    Switch(checked = aprs, onCheckedChange = { aprs = it })
                }
                inputError?.let { Text(it, color = K10Red) }
                TextButton(onClick = { onSave(K10Channel.empty(channel.index)) }) {
                    Text(stringResource(R.string.ch_clear_slot), color = K10Red)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val mhz = rxText.toDoubleOrNull()
                val offset = offText.toDoubleOrNull()
                if (mhz == null || mhz !in 25.0..580.0 || offset == null || offset !in 0.0..999.99999 ||
                    (rxTone.isNotBlank() && rxTone.toDoubleOrNull()?.let { it == 0.0 || it in 67.0..254.1 } != true) ||
                    (txTone.isNotBlank() && txTone.toDoubleOrNull()?.let { it == 0.0 || it in 67.0..254.1 } != true)) {
                    inputError = "请检查接收频率、频差和亚音"
                    return@TextButton
                }
                try { io.github.f0c.k10bleplus.protocol.Stock53.nameBytes(name, 16) }
                catch (e: IllegalArgumentException) { inputError = e.message; return@TextButton }
                val rxHz = K10Channel.fromMHz(mhz)
                // DCS is kept while its tone field is left empty; a CTCSS tone or 0 replaces it
                val rxDcs = rxTone.isBlank()
                val txDcs = txTone.isBlank()
                val offHz = K10Channel.fromMHz(offset)
                val rxCt = ((rxTone.toDoubleOrNull() ?: 0.0) * 10.0).roundToInt().coerceAtLeast(0)
                val txCt = ((txTone.toDoubleOrNull() ?: 0.0) * 10.0).roundToInt().coerceAtLeast(0)
                onSave(
                    channel.copy(
                        rxFreq10Hz = rxHz,
                        txOffset10Hz = offHz,
                        offsetDir = offsetDir,
                        txPower = txPower,
                        bandwidth = bandwidth,
                        modulation = modulation,
                        rxCtcssTenths = rxCt,
                        txCtcssTenths = txCt,
                        rxDcsType = if (rxDcs) channel.rxDcsType else 0,
                        txDcsType = if (txDcs) channel.txDcsType else 0,
                        busyLock = busyLock,
                        aprs = aprs,
                        name = name
                    )
                )
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun ChannelBands(rows:List<K10Channel>,edit:(K10Channel)->Unit) {
    val groups=remember(rows){rows.filterNot{it.isEmpty}.groupBy { when {
        it.rxFreqMHz<136->0
        it.rxFreqMHz<174->1
        it.rxFreqMHz<400->2
        it.rxFreqMHz<470->3
        else->4
    } }.toSortedMap()}
    val edges=listOf(25,136,174,400,470,580)
    Surface(shape=RoundedCornerShape(14.dp),color=Panel) {
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Text("接收频率分布 · 点按编辑",fontWeight=FontWeight.SemiBold,color=Ink)
            groups.forEach { (i,channels)->
                val lo=edges[i]
                val hi=edges[i+1]
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text("$lo–$hi MHz",Modifier.width(105.dp),style=MaterialTheme.typography.labelMedium,color=Muted)
                    val grid=Outline
                    val marker=Accent
                    Canvas(Modifier.weight(1f).height(34.dp).pointerInput(channels){
                        detectTapGestures { pt->
                            val freq=lo+pt.x/size.width*(hi-lo)
                            channels.minByOrNull { kotlin.math.abs(it.rxFreqMHz-freq) }?.let(edit)
                        }
                    }){
                        drawRect(grid)
                        for(ch in channels){
                            val x=((ch.rxFreqMHz-lo)/(hi-lo)).coerceIn(0.0,1.0).toFloat()*size.width
                            drawLine(marker,Offset(x,3f),Offset(x,size.height-3f),2.dp.toPx())
                        }
                    }
                    Text("  "+channels.size,style=MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
