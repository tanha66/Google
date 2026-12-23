package ir.rahgozar.vpn.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import android.provider.Settings
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ir.rahgozar.vpn.BuildConfig
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.core.Core
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.net.Diagnostics
import ir.rahgozar.vpn.net.SpeedTester
import ir.rahgozar.vpn.net.Warp
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ir.rahgozar.vpn.service.RahgozarVpnService
import ir.rahgozar.vpn.service.TunnelState
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onLanguageChanged: () -> Unit) {
    val language by Store.language.collectAsState()
    val ipv6 by Store.ipv6.collectAsState()
    val lanDirect by Store.lanDirect.collectAsState()
    val iranDirect by Store.iranDirect.collectAsState()
    val dnsThroughProxy by Store.dnsThroughProxy.collectAsState()
    val allowBypass by Store.allowBypass.collectAsState()
    val autoSelect by Store.autoSelect.collectAsState()
    val autoTest by Store.autoTest.collectAsState()
    val tlsFragment by Store.tlsFragment.collectAsState()
    val mux by Store.mux.collectAsState()
    var addingWarp by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    val torMode by Store.torMode.collectAsState()
    val logs by TunnelState.logs.collectAsState()

    var dnsField by remember { mutableStateOf(Store.dnsServer.value) }
    var showLogs by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var stages by remember { mutableStateOf(emptyList<Diagnostics.Stage>()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var coreLogs by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(showLogs) {
        if (showLogs) {
            coreLogs = withContext(Dispatchers.IO) {
                runCatching {
                    val file = RahgozarVpnService.coreLogFile(context)
                    val core = if (file.exists()) file.readLines().takeLast(200) else emptyList()
                    val crash = java.io.File(context.filesDir, "crash.log")
                    if (crash.exists()) listOf("--- crash ---") + crash.readLines().take(40) + core else core
                }.getOrDefault(emptyList())
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        SectionTitle(stringResource(R.string.settings_language))
        LanguageRow(
            label = stringResource(R.string.settings_language_system),
            selected = language == "system",
        ) {
            Store.setLanguage("system")
            onLanguageChanged()
        }
        LanguageRow(
            label = stringResource(R.string.settings_language_fa),
            selected = language == "fa",
        ) {
            Store.setLanguage("fa")
            onLanguageChanged()
        }
        LanguageRow(
            label = stringResource(R.string.settings_language_en),
            selected = language == "en",
        ) {
            Store.setLanguage("en")
            onLanguageChanged()
        }

        SectionTitle(stringResource(R.string.settings_network))
        SwitchRow(
            title = stringResource(R.string.settings_ipv6),
            subtitle = stringResource(R.string.settings_ipv6_desc),
            checked = ipv6,
            onCheckedChange = { Store.setIpv6(it) },
        )
        SwitchRow(
            title = stringResource(R.string.settings_bypass),
            checked = allowBypass,
            onCheckedChange = { Store.setAllowBypass(it) },
        )

        SectionTitle(stringResource(R.string.settings_smart))
        SwitchRow(
            title = stringResource(R.string.settings_auto_select),
            subtitle = stringResource(R.string.settings_auto_select_desc),
            checked = autoSelect,
            onCheckedChange = { Store.setAutoSelect(it) },
        )
        SwitchRow(
            title = stringResource(R.string.settings_auto_test),
            subtitle = stringResource(R.string.settings_auto_test_desc),
            checked = autoTest,
            onCheckedChange = { Store.setAutoTest(it) },
        )

        SectionTitle(stringResource(R.string.settings_dns))
        SwitchRow(
            title = stringResource(R.string.settings_dns_remote),
            checked = dnsThroughProxy,
            onCheckedChange = { Store.setDnsThroughProxy(it) },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = dnsField,
                onValueChange = { dnsField = it },
                label = { Text(stringResource(R.string.settings_dns_server)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { Store.setDnsServer(dnsField) }) {
                Text(stringResource(R.string.sources_save))
            }
        }
        Text(
            text = stringResource(R.string.settings_dns_server_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SectionTitle(stringResource(R.string.settings_routing))
        SwitchRow(
            title = stringResource(R.string.settings_iran_direct),
            checked = iranDirect,
            onCheckedChange = { Store.setIranDirect(it) },
        )
        SwitchRow(
            title = stringResource(R.string.settings_lan_direct),
            checked = lanDirect,
            onCheckedChange = { Store.setLanDirect(it) },
        )
        SwitchRow(
            title = stringResource(R.string.settings_tls_fragment),
            subtitle = stringResource(R.string.settings_tls_fragment_desc),
            checked = tlsFragment,
            onCheckedChange = { Store.setTlsFragment(it) },
        )
        SwitchRow(
            title = stringResource(R.string.settings_mux),
            subtitle = stringResource(R.string.settings_mux_desc),
            checked = mux,
            onCheckedChange = { Store.setMux(it) },
        )

        SectionTitle(stringResource(R.string.settings_warp))
        Text(
            text = stringResource(R.string.settings_warp_desc),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !addingWarp,
            onClick = {
                addingWarp = true
                scope.launch {
                    val added = runCatching { Warp.add() }.getOrDefault(false)
                    addingWarp = false
                    Store.showMessage(
                        if (added) {
                            context.getString(R.string.warp_added)
                        } else {
                            context.getString(R.string.warp_failed)
                        },
                    )
                }
            },
        ) {
            Text(stringResource(if (addingWarp) R.string.warp_adding else R.string.warp_add))
        }

        SectionTitle(stringResource(R.string.tor_title))
        Text(
            text = stringResource(R.string.tor_desc),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SwitchRow(
            title = stringResource(R.string.tor_switch),
            subtitle = stringResource(R.string.tor_switch_desc),
            checked = torMode,
            onCheckedChange = {
                Store.setTorMode(it)
                Store.showMessage(context.getString(R.string.tor_reconnect))
            },
        )
        TextButton(
            onClick = {
                val intent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://f-droid.org/packages/org.torproject.android/"),
                )
                runCatching { context.startActivity(intent) }
            },
        ) {
            Text(stringResource(R.string.tor_install))
        }

        SectionTitle(stringResource(R.string.diag_title))
        Text(
            text = stringResource(R.string.diag_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !checking,
            onClick = {
                checking = true
                scope.launch {
                    stages = Diagnostics.run(Store.selectedProfile())
                    checking = false
                }
            },
        ) {
            Text(stringResource(if (checking) R.string.diag_running else R.string.diag_run))
        }
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !scanning,
            onClick = {
                val profile = Store.selectedProfile()
                if (profile == null) {
                    Store.showMessage(context.getString(R.string.servers_empty))
                    return@Button
                }
                scanning = true
                scope.launch {
                    val variants = SpeedTester.scanTransports(profile)
                    scanning = false
                    for (variant in variants) {
                        TunnelState.log(
                            "scan ${profile.name}: ${variant.label} -> " +
                                (if (variant.ok) "ok " else "fail ") + variant.detail,
                        )
                    }
                    val winner = variants.firstOrNull { it.ok }
                    Store.showMessage(
                        if (winner != null) {
                            context.getString(R.string.scan_ok, winner.label)
                        } else {
                            context.getString(R.string.scan_failed)
                        },
                    )
                }
            },
        ) {
            Text(stringResource(if (scanning) R.string.scan_running else R.string.scan_run))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            enabled = !checking,
            onClick = {
                checking = true
                scope.launch {
                    val verdict = SpeedTester.selfTest()
                    TunnelState.log("engine self test: $verdict")
                    checking = false
                    Store.showMessage(verdict)
                }
            },
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(stringResource(R.string.settings_engine_test))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:${context.packageName}"))
                runCatching { context.startActivity(intent) }
            },
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(stringResource(R.string.settings_battery_free))
        }
        for (stage in stages) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = (if (stage.ok) "\u2713  " else "\u2717  ") + stringResource(stage.titleRes),
                style = MaterialTheme.typography.bodySmall,
                color = if (stage.ok) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
            Text(
                text = stage.detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionTitle(stringResource(R.string.settings_about))
        Text(
            text = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            text = stringResource(R.string.settings_core_version, Core.version()),
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        Row {
            TextButton(onClick = { showLogs = true }) {
                Text(stringResource(R.string.settings_logs))
            }
            TextButton(onClick = { TunnelState.clearLogs() }) {
                Text(stringResource(R.string.settings_clear_logs))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.settings_legal),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
    }

    if (showLogs) {
        AlertDialog(
            onDismissRequest = { showLogs = false },
            title = { Text(stringResource(R.string.settings_logs)) },
            text = {
                Column(
                    modifier = Modifier
                        .height(320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (logs.isEmpty()) {
                        Text("—", style = MaterialTheme.typography.bodySmall)
                    } else {
                        for (line in logs) {
                            Text(text = line, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (coreLogs.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = stringResource(R.string.report_core_section),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        for (line in coreLogs.takeLast(80)) {
                            Text(text = line, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val version = runCatching {
                        context.packageManager.getPackageInfo(context.packageName, 0).versionName
                    }.getOrNull() ?: "?"
                    val report = buildString {
                        appendLine("Rahgozar $version · core ${Core.version()}")
                        appendLine("--- app ---")
                        logs.forEach { appendLine(it) }
                        appendLine("--- core ---")
                        coreLogs.takeLast(200).forEach { appendLine(it) }
                    }
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Rahgozar report")
                        putExtra(Intent.EXTRA_TEXT, report)
                    }
                    runCatching { context.startActivity(Intent.createChooser(intent, null)) }
                }) {
                    Text(stringResource(R.string.report_share))
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogs = false }) {
                    Text(stringResource(R.string.sources_cancel))
                }
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Spacer(Modifier.height(16.dp))
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun LanguageRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    subtitle: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
