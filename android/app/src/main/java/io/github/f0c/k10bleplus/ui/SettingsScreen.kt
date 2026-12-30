package io.github.f0c.k10bleplus.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import io.github.f0c.k10bleplus.R
import io.github.f0c.k10bleplus.store.RadioViewModel
import io.github.f0c.k10bleplus.store.SettingsSource
import io.github.f0c.k10bleplus.store.ThemeMode
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import io.github.f0c.k10bleplus.ui.theme.K10Green
import io.github.f0c.k10bleplus.ui.theme.K10Orange
import io.github.f0c.k10bleplus.ui.theme.K10Red

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: RadioViewModel,navigate:(String)->Unit) {
    var showAcars by remember { mutableStateOf(false) }
    val acarsProvider by vm.acars.provider.collectAsState()
    val acarsModel by vm.acars.activeModel.collectAsState()
    val acarsKey by vm.acars.configured.collectAsState()
    val inference by vm.acars.inferUnits.collectAsState()
    if(showAcars)AcarsSettings(vm.acars){showAcars=false}
    val firmware by vm.ble.firmwareVersion.collectAsState()
    val appearance by vm.theme.collectAsState()
    val live by vm.liveReady.collectAsState()
    val banner by vm.statusBanner.collectAsState()
    val sending by vm.packetSending.collectAsState()
    val listening by vm.audio.wanted.collectAsState()
    val tracking by vm.tracker.tracking.collectAsState()
    val shortwave by vm.shortwave.collectAsState()
    val context = LocalContext.current
    val bleState by vm.ble.state.collectAsState()
    val isBusy by vm.isBusy.collectAsState()
    val progress by vm.progress.collectAsState()
    val settings by vm.stockSettings.collectAsState()
    val settingsSource by vm.settingsSource.collectAsState()
    val settingsDirty by vm.settingsDirty.collectAsState()
    val logs by vm.logs.collectAsState()
    val calBackup by vm.calibrationBackup.collectAsState()
    val calSha by vm.calibrationSha256.collectAsState()

    val editable=settingsSource==SettingsSource.RADIO && bleState.isConnected && !isBusy && !sending
    val access=bleState.isConnected && firmware.isNotBlank() && !isBusy && !sending && !listening && !tracking && shortwave?.active!=true
    var confirmRead by remember { mutableStateOf(false) }
    var exportNote by remember { mutableStateOf("") }
    if(confirmRead)androidx.compose.material3.AlertDialog(
        onDismissRequest={confirmRead=false},title={Text("重新读取手台设置？")},
        text={Text("将放弃本页尚未写入的修改。")},
        confirmButton={Button(onClick={confirmRead=false;vm.readRadioSettings()}){Text("重新读取")}},
        dismissButton={OutlinedButton(onClick={confirmRead=false}){Text("取消")}})
    var showLogs by remember { mutableStateOf(false) }
    var langMenu by remember { mutableStateOf(false) }

    val calExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val data = calBackup ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            try {
                checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(data) }
                exportNote="校准备份已导出"
                vm.appendLog(exportNote)
            } catch (e: Exception) {
                exportNote="无法导出备份，请重新选择保存位置"
                vm.appendLog(exportNote)
            }
        }
    }

    val languages = listOf(
        "" to "System",
        "en" to "English",
        "zh-CN" to "简体中文",
        "zh-TW" to "繁體中文",
        "ja" to "日本語",
        "es" to "Español",
        "fr" to "Français"
    )

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.tab_settings), fontWeight = FontWeight.SemiBold) })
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
            Surface(shape=RoundedCornerShape(14.dp),tonalElevation=2.dp){
                Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("手台固件",fontWeight=FontWeight.SemiBold)
                    Text(when{
                        !bleState.isConnected->"未连接手台"
                        firmware.isBlank()->"正在识别手台…"
                        live->"$firmware · 工作台已就绪"
                        else->"$firmware · 尚未收到工作台状态"
                    },color=if(live)K10Green else Muted)
                    Text("主固件在升级模式下安装。正常开机后，到槽位页连接有线 USB 核对图标和运行库。",style=MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        OutlinedButton({navigate("fw")},enabled=!isBusy && !sending,modifier=Modifier.weight(1f)){Text("进入固件页")}
                        OutlinedButton({navigate("slots")},enabled=!isBusy && !sending,modifier=Modifier.weight(1f)){Text("检查资源")}
                    }
                }
            }
            Surface(shape=RoundedCornerShape(14.dp),tonalElevation=2.dp){
                Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("ACARS 报文解析",fontWeight=FontWeight.SemiBold)
                    Text(acarsProvider.title+" · "+acarsModel.ifBlank{"未选择模型"},color=Accent)
                    Text(if(acarsKey)"已配置密钥 · 仅在确认后发送单条报文" else "本地译读可离线使用，AI 解析需配置密钥或授权",style=MaterialTheme.typography.bodySmall)
                    OutlinedButton({showAcars=true},modifier=Modifier.fillMaxWidth()){Text("AI 服务与模型")}
                    HorizontalDivider()
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text("单位推测",fontWeight=FontWeight.Medium)
                            Text("对照同报字段和常见量级，单列候选单位和依据。",style=MaterialTheme.typography.bodySmall,color=Muted)
                        }
                        Switch(checked=inference,onCheckedChange=vm.acars::setInference)
                    }
                }
            }
            SectionLabel(stringResource(R.string.app_preferences))
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.appearance),fontWeight=FontWeight.Medium)
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()){
                        ThemeMode.entries.forEachIndexed { i,mode ->
                            SegmentedButton(
                                selected=mode==appearance,onClick={vm.setTheme(mode)},
                                shape=SegmentedButtonDefaults.itemShape(index=i,count=ThemeMode.entries.size),
                                icon={}
                            ){
                                Text(stringResource(when(mode){
                                    ThemeMode.SYSTEM->R.string.appearance_system
                                    ThemeMode.LIGHT->R.string.appearance_light
                                    ThemeMode.DARK->R.string.appearance_dark
                                }),style=MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    HorizontalDivider()
                    Row(
                        Modifier.fillMaxWidth().clickable { langMenu = true }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.settings_language), modifier = Modifier.weight(1f))
                        val currentTag = AppCompatDelegate.getApplicationLocales().toLanguageTags()
                        val label = languages.firstOrNull { it.first == currentTag }?.second ?: "System"
                        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        DropdownMenu(expanded = langMenu, onDismissRequest = { langMenu = false }) {
                            languages.forEach { (tag, name) ->
                                DropdownMenuItem(text = { Text(name) }, onClick = {
                                    langMenu = false
                                    val list = if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList()
                                    else LocaleListCompat.forLanguageTags(tag)
                                    AppCompatDelegate.setApplicationLocales(list)
                                })
                            }
                        }
                    }
                }
            }

            // 2. Radio Settings Read / Write
            SectionLabel(stringResource(R.string.settings_radio_section))
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if(banner!=null) Text(banner.orEmpty(),style=MaterialTheme.typography.bodySmall,color=Accent)
                    if(bleState.isConnected && !access && !isBusy)Text("请等待手台就绪，先结束收音、短波或跟踪。",style=MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.status))
                        Text(
                            when (settingsSource) {
                                SettingsSource.DEFAULTS -> stringResource(R.string.settings_not_read)
                                SettingsSource.RADIO -> if (settingsDirty) stringResource(R.string.settings_dirty) else stringResource(R.string.settings_synced)
                                SettingsSource.FILE -> "File"
                            },
                            color = if (settingsSource == SettingsSource.RADIO && !settingsDirty) K10Green else K10Orange,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { if(settingsDirty)confirmRead=true else vm.readRadioSettings() },
                            contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=4.dp),
                            enabled = access,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.ch_read_radio), maxLines = 1)
                        }
                        Button(
                            onClick = { vm.writeRadioSettings() },
                            contentPadding=androidx.compose.foundation.layout.PaddingValues(horizontal=4.dp),
                            enabled = access && editable && settingsDirty && vm.validBootLines(settings),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Upload, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.ch_write_radio), maxLines = 1)
                        }
                    }
                    if (isBusy) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())

                    HorizontalDivider()
                    if(settingsSource!=SettingsSource.RADIO){
                        Text("先读取手台设置，再修改和写入。",style=MaterialTheme.typography.bodySmall,color=Muted)
                    }else{
                    ToggleRow(editable,stringResource(R.string.settings_dual_watch), settings.dualWatch) { v ->
                        vm.updateStockSettings { it.copy(dualWatch = v) }
                    }
                    ToggleRow(editable,stringResource(R.string.settings_key_beep), settings.keyBeep) { v ->
                        vm.updateStockSettings { it.copy(keyBeep = v) }
                    }
                    ToggleRow(editable,stringResource(R.string.settings_tail_elim), settings.tailEliminate) { v ->
                        vm.updateStockSettings { it.copy(tailEliminate = v) }
                    }
                    ToggleRow(editable,"GNSS", settings.gpsEnable) { v ->
                        vm.updateStockSettings { it.copy(gpsEnable = v) }
                    }

                    OutlinedTextField(
                        enabled=editable,
                        value = settings.bootMsgLine1,
                        onValueChange = { v -> vm.updateStockSettings { it.copy(bootMsgLine1 = v.take(16)) } },
                        label = { Text(stringResource(R.string.settings_boot_line1)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        enabled=editable,
                        value = settings.bootMsgLine2,
                        onValueChange = { v -> vm.updateStockSettings { it.copy(bootMsgLine2 = v.take(16)) } },
                        label = { Text(stringResource(R.string.settings_boot_line2)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if(!vm.validBootLines(settings))Text("每行限 16 字节，请使用 GB2312 中文或英文。",color=K10Red)
                    }
                }
            }

            // 4. Factory Calibration Backup
            SectionLabel(stringResource(R.string.settings_calibration_section))
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { vm.backupCalibrationSector() },
                            enabled = access,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Shield, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.backup))
                        }
                        OutlinedButton(
                            onClick = { calExporter.launch("k10_calibration_0x020000.bin") },
                            enabled = calBackup != null,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.export))
                        }
                    }
                    if(exportNote.isNotEmpty())Text(exportNote,style=MaterialTheme.typography.bodySmall)
                    if (calSha.isNotEmpty()) {
                        Text("SHA-256: ${calSha.take(16)}...", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = K10Green)
                    }
                    Text(
                        stringResource(R.string.settings_calibration_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 5. Diagnostics Logs
            SectionLabel(stringResource(R.string.settings_diagnostics))
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("K10 Logs", logs.joinToString("\n")))
                            },
                            enabled = logs.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.copy))
                        }
                        OutlinedButton(
                            onClick = { vm.clearLogs() },
                            enabled = logs.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null, tint = K10Red)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.clear), color = K10Red)
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().clickable { showLogs = !showLogs }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.settings_logs_count, logs.size), modifier = Modifier.weight(1f))
                        Text(if (showLogs) "▲" else "▼", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (showLogs) {
                        logs.takeLast(40).reversed().forEach { line ->
                            Text(line, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp)
    )
}

@Composable
private fun ToggleRow(enabled:Boolean,title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f))
        Switch(enabled=enabled,checked = checked, onCheckedChange = onCheckedChange)
    }
}
