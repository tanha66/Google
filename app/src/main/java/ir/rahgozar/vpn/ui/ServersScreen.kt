package ir.rahgozar.vpn.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search

import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.core.Transports
import ir.rahgozar.vpn.data.Countries
import ir.rahgozar.vpn.data.Profile
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.net.Warp
import ir.rahgozar.vpn.net.SpeedTester
import ir.rahgozar.vpn.net.SubscriptionRepository
import ir.rahgozar.vpn.service.RahgozarVpnService
import ir.rahgozar.vpn.service.TunnelState
import kotlinx.coroutines.launch
import java.util.Locale

private const val TEST_BATCH = 40
private const val AUTO_TEST_BATCH = 24
private const val COUNTRY_TEST_BATCH = 8

@Composable
fun ServersScreen(onConnect: () -> Unit) {
    val profiles by Store.profiles.collectAsState()
    val selectedId by Store.selectedId.collectAsState()
    val refreshing by Store.refreshing.collectAsState()
    val testing by SpeedTester.testing.collectAsState()
    val failureReasons by SpeedTester.lastError.collectAsState()
    val tested by SpeedTester.done.collectAsState()
    val testTotal by SpeedTester.total.collectAsState()
    val status by TunnelState.status.collectAsState()
    val autoTest by Store.autoTest.collectAsState()

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val language by Store.language.collectAsState()
    val persian = remember(language) {
        when (language) {
            "fa" -> true
            "en" -> false
            else -> Locale.getDefault().language == "fa"
        }
    }

    var filter by remember { mutableStateOf("") }
    var addingWarp by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var healthyOnly by remember { mutableStateOf(false) }
    var port443Only by remember { mutableStateOf(false) }
    var survivableOnly by remember { mutableStateOf(false) }
    var showList by remember { mutableStateOf(false) }

    val connected = status == TunnelState.Status.CONNECTED || status == TunnelState.Status.CONNECTING

    val visible = remember(profiles, filter, healthyOnly, port443Only, survivableOnly) {
        val base = if (healthyOnly) profiles.filter { !it.dead && it.tested } else profiles
        val ports = if (port443Only) base.filter { it.port == 443 } else base
        val survivable = if (survivableOnly) ports.filter { Transports.survivesIran(it) } else ports
        val matching = if (filter.isBlank()) {
            survivable
        } else {
            survivable.filter { profile ->
                profile.name.contains(filter, ignoreCase = true) ||
                    profile.server.contains(filter, ignoreCase = true) ||
                    profile.protocol.contains(filter, ignoreCase = true)
            }
        }
        Store.rankedProfiles(matching)
    }

    // One pass over the visible list keeps the grid cheap to recompose.
    val groups = remember(visible) {
        val buckets = LinkedHashMap<String, MutableList<Profile>>()
        for (profile in visible) {
            val iso = Countries.isoOf(profile.name)
            buckets.getOrPut(iso) { ArrayList() }.add(profile)
        }
        buckets.map { (iso, list) ->
            val ordered = Store.rankedProfiles(list)
            val bestWorking = ordered.firstOrNull { it.tested && !it.dead }
            CountryGroup(iso, list, bestWorking, ordered.firstOrNull())
        }.sortedWith(
            compareByDescending<CountryGroup> { it.bestWorking != null }
                .thenByDescending { it.bestWorking?.speedKbps ?: -1 }
                .thenByDescending { it.profiles.size },
        )
    }

    fun recordOutcome(profile: Profile, outcome: SpeedTester.Outcome) =
        SpeedTester.record(profile, outcome)

    fun runTests(
        targets: List<Profile>,
        autoConnect: Boolean = false,
        onFinished: () -> Unit = {},
    ) {
        if (connected) {
            Store.showMessage(context.getString(R.string.servers_test_needs_disconnect))
            return
        }
        if (targets.isEmpty()) {
            Store.showMessage(context.getString(R.string.servers_empty))
            return
        }
        SpeedTester.start(
            targets = targets,
            onResult = { profile, outcome -> recordOutcome(profile, outcome) },
            onFinished = {
                onFinished()
                val best = Store.bestProfile()
                val failures = SpeedTester.reasons.value
                val healthy = (targets.size - failures.values.sum()).coerceAtLeast(0)
                val detail = failures.entries
                    .sortedByDescending { it.value }
                    .take(3)
                    .joinToString("، ") { "${it.key}×${it.value}" }
                    .ifEmpty { "-" }
                val summary = context.getString(
                    R.string.servers_test_done_reasons,
                    targets.size,
                    healthy,
                    detail,
                )
                if (autoConnect && best != null && !best.dead) {
                    Store.setSelected(best)
                    Store.showMessage(summary)
                    Handler(Looper.getMainLooper()).post { onConnect() }
                } else {
                    Store.showMessage(summary)
                }
            },
        )
    }

    fun connectCountry(group: CountryGroup) {
        val working = group.bestWorking
        if (working != null && !working.dead) {
            Store.setSelected(working)
            if (status == TunnelState.Status.CONNECTED) {
                RahgozarVpnService.reload(context)
            } else if (connected) {
                // still connecting, nothing to do
            } else {
                onConnect()
            }
            return
        }
        if (connected) {
            Store.showMessage(context.getString(R.string.servers_test_needs_disconnect))
            return
        }
        // nothing measured for this country yet: measure a few candidates first
        val candidates = Store.rankedProfiles(group.profiles).take(COUNTRY_TEST_BATCH)
        if (candidates.isEmpty()) {
            Store.showMessage(context.getString(R.string.servers_empty))
            return
        }
        Store.showMessage(
            context.getString(
                R.string.servers_testing_country,
                Countries.name(group.iso, persian),
            ),
        )
        SpeedTester.start(
            targets = candidates,
            onResult = { profile, outcome -> recordOutcome(profile, outcome) },
            onFinished = {
                val best = Store.rankedProfiles(
                    Store.profiles.value.filter { Countries.isoOf(it.name) == group.iso },
                ).firstOrNull { it.tested && !it.dead }
                if (best != null) {
                    Store.setSelected(best)
                    Handler(Looper.getMainLooper()).post { onConnect() }
                } else {
                    Store.showMessage(
                        context.getString(
                            R.string.servers_no_country_server,
                            Countries.name(group.iso, persian),
                        ),
                    )
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircleIconButton(onClick = { showAdd = true }) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = stringResource(R.string.sources_add),
                    tint = Neon,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Brush.verticalGradient(listOf(CardSurfaceAlt, CardSurface)))
                    .border(1.dp, Neon.copy(alpha = 0.28f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            ) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            text = stringResource(R.string.servers_filter),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = null,
                            tint = Neon.copy(alpha = 0.8f),
                        )
                    },
                    singleLine = false,
                    maxLines = 2,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                    ),
                )
            }
            Spacer(Modifier.width(10.dp))
            // WireGuard to Cloudflare is the one path that needs no channel and
            // no purchased server, so it belongs one tap from the list.
            CircleIconButton(
                enabled = !addingWarp,
                onClick = {
                    addingWarp = true
                    scope.launch {
                        val added = runCatching { Warp.add() }.getOrDefault(false)
                        addingWarp = false
                        Store.showMessage(
                            context.getString(if (added) R.string.warp_added else R.string.warp_failed),
                        )
                    }
                },
            ) {
                if (addingWarp) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        Icons.Filled.Bolt,
                        contentDescription = stringResource(R.string.servers_add_warp),
                        tint = Neon,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            CircleIconButton(
                enabled = !refreshing,
                onClick = {
                    scope.launch {
                        val links = SubscriptionRepository.updateAll()
                        Store.showMessage(
                            context.getString(
                                R.string.servers_refreshed,
                                links,
                                Store.profiles.value.size,
                            ),
                        )
                        if (autoTest && links > 0) {
                            runTests(Store.testCandidates(AUTO_TEST_BATCH))
                        }
                    }
                },
            ) {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = Neon,
                    )
                } else {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.servers_refresh),
                        tint = Neon,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        if (showAdd) AddConfigDialog(onDismiss = { showAdd = false })

        Spacer(Modifier.height(10.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    if (testing) {
                        SpeedTester.cancel()
                    } else {
                        runTests(Store.testCandidates(TEST_BATCH))
                    }
                },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Neon,
                    contentColor = Color(0xFF03231B),
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Icon(
                    imageVector = if (testing) Icons.Filled.Close else Icons.Filled.Bolt,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(
                        if (testing) R.string.servers_test_stop else R.string.servers_speed_test,
                    ),
                    fontWeight = FontWeight.SemiBold,
                )
            }

            OutlinedButton(
                enabled = !testing && visible.isNotEmpty(),
                onClick = { runTests(visible, autoConnect = true) },
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, Neon.copy(alpha = 0.45f)),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Schedule,
                    contentDescription = null,
                    tint = Neon,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.servers_test_all), color = Neon)
            }

            OutlinedButton(
                enabled = false,
                onClick = {},
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.DateRange,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.servers_count, visible.size),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (testing) {
            Spacer(Modifier.height(8.dp))
            ProgressBar(fraction = if (testTotal > 0) tested.toFloat() / testTotal else 0f)
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.servers_test_progress, tested, testTotal),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(6.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterPill(
                    label = stringResource(R.string.servers_healthy_only),
                    emoji = "\uD83D\uDE80",
                    checked = healthyOnly,
                    onToggle = { healthyOnly = !healthyOnly },
                )
                FilterPill(
                    label = stringResource(R.string.servers_port443_only),
                    emoji = "\uD83C\uDF10",
                    checked = port443Only,
                    onToggle = { port443Only = !port443Only },
                )
                FilterPill(
                    label = stringResource(R.string.servers_survivable_only),
                    emoji = "\u26A1",
                    checked = survivableOnly,
                    onToggle = { survivableOnly = !survivableOnly },
                )
            }
            ShieldHero(
                modifier = Modifier.weight(1f),
                active = !testing && visible.any { it.tested && !it.dead },
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(
                    if (showList) R.string.servers_show_countries else R.string.servers_show_list,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = Neon,
                modifier = Modifier
                    .weight(1f)
                    .clickable { showList = !showList },
            )
            Text(
                text = stringResource(R.string.servers_connect_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = showList,
                onCheckedChange = { showList = it },
            )
        }

        val sweepReasons = SpeedTester.reasons.collectAsState().value
        if (!testing && sweepReasons.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            ReasonBanner(sweepReasons)
        }

        Spacer(Modifier.height(8.dp))

        if (profiles.isEmpty()) {
            Text(
                text = stringResource(R.string.servers_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }

        if (visible.isEmpty()) {
            Text(
                text = stringResource(R.string.servers_no_match),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }

        if (showList) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items = visible, key = { it.id }) { profile ->
                    ServerRow(
                        profile = profile,
                        selected = profile.id == selectedId,
                        reason = failureReasons[profile.id],
                        onSelect = {
                            Store.setSelected(profile)
                            if (status == TunnelState.Status.CONNECTED) {
                                RahgozarVpnService.reload(context)
                            } else if (!connected) {
                                onConnect()
                            }
                        },
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items = groups, key = { it.iso }) { group ->
                    CountryCard(
                        group = group,
                        persian = persian,
                        selected = group.profiles.any { it.id == selectedId },
                        onClick = { connectCountry(group) },
                    )
                }
            }
        }
    }
}

private class CountryGroup(
    val iso: String,
    val profiles: List<Profile>,
    val bestWorking: Profile?,
    val bestAny: Profile?,
)

@Composable
private fun CountryCard(
    group: CountryGroup,
    persian: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val detail = when {
        group.bestWorking != null -> {
            val working = group.bestWorking
            if (working.latencyMs <= 0) {
                // Connected once, never measured: -1 is not a latency.
                stringResource(R.string.servers_untested)
            } else {
                val latency = stringResource(R.string.servers_latency, working.latencyMs)
                if (working.speedKbps > 0) "$latency · ${speedText(working.speedKbps)}" else latency
            }
        }

        group.profiles.any { it.tested } -> stringResource(R.string.servers_dead)
        else -> stringResource(R.string.servers_untested)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = Countries.flag(group.iso), fontSize = 30.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                text = Countries.name(group.iso, persian),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.servers_country_count, group.profiles.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = when {
                    group.bestWorking != null -> MaterialTheme.colorScheme.primary
                    group.profiles.any { it.tested } -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
            )
        }
    }
}

/** Rounded switch row with an emoji, the way the design shows filters. */
@Composable
private fun FilterPill(label: String, emoji: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(
                if (checked) Neon.copy(alpha = 0.18f) else CardSurfaceAlt.copy(alpha = 0.7f),
            )
            .border(
                1.dp,
                if (checked) Neon.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outline,
                RoundedCornerShape(50),
            )
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = emoji, fontSize = 14.sp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (checked) Neon else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(if (checked) Neon else MaterialTheme.colorScheme.outline),
        )
    }
}

@Composable
private fun ServerRow(
    profile: Profile,
    selected: Boolean,
    reason: String?,
    onSelect: () -> Unit,
) {
    val accent = when {
        profile.dead -> MaterialTheme.colorScheme.error
        profile.tested && profile.latencyMs > 0 -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarsIcon(color = accent)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = profile.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(CardSurfaceAlt)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = profile.protocol + " · " + Transports.of(profile).label +
                                " · " + profile.server + ":" + profile.port,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    StatusChip(
                        text = resultLine(profile, reason),
                        ok = !profile.dead && profile.tested && profile.latencyMs > 0,
                    )
                }
            }
            Text(
                text = Countries.flag(Countries.isoOf(profile.name)),
                fontSize = 18.sp,
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = stringResource(R.string.servers_selected),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun ProgressBar(fraction: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .background(
                color = CardSurfaceAlt,
                shape = RoundedCornerShape(3.dp),
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .background(
                    brush = Brush.horizontalGradient(listOf(Neon, Violet)),
                    shape = RoundedCornerShape(3.dp),
                ),
        )
    }
}

@Composable
private fun resultLine(profile: Profile, reason: String? = null): String {
    if (profile.dead) {
        val dead = stringResource(R.string.servers_dead)
        return if (reason.isNullOrBlank()) dead else "$dead · ${reason.take(40)}"
    }
    if (!profile.tested || profile.latencyMs <= 0) return stringResource(R.string.servers_untested)
    val latency = stringResource(R.string.servers_latency, profile.latencyMs)
    return if (profile.speedKbps > 0) {
        "${latency} · ${speedText(profile.speedKbps)}"
    } else {
        latency
    }
}

private fun speedText(kbps: Int): String = if (kbps >= 1000) {
    String.format(Locale.US, "%.1f Mbps", kbps / 1000.0)
} else {
    String.format(Locale.US, "%d kbps", kbps)
}
