package ir.rahgozar.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.data.Profile
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.net.SpeedTester
import ir.rahgozar.vpn.net.SubscriptionRepository
import ir.rahgozar.vpn.service.RahgozarVpnService
import ir.rahgozar.vpn.service.TunnelState
import kotlinx.coroutines.launch
import java.util.Locale

private const val TEST_BATCH = 30
private const val AUTO_TEST_BATCH = 15

@Composable
fun ServersScreen() {
    val profiles by Store.profiles.collectAsState()
    val selectedId by Store.selectedId.collectAsState()
    val refreshing by Store.refreshing.collectAsState()
    val testing by SpeedTester.testing.collectAsState()
    val tested by SpeedTester.done.collectAsState()
    val testTotal by SpeedTester.total.collectAsState()
    val status by TunnelState.status.collectAsState()
    val autoTest by Store.autoTest.collectAsState()

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var filter by remember { mutableStateOf("") }
    var healthyOnly by remember { mutableStateOf(false) }

    val visible = remember(profiles, filter, healthyOnly) {
        val base = if (healthyOnly) {
            profiles.filter { !it.dead && it.tested }
        } else {
            profiles
        }
        val matching = if (filter.isBlank()) {
            base
        } else {
            base.filter { profile ->
                profile.name.contains(filter, ignoreCase = true) ||
                    profile.server.contains(filter, ignoreCase = true) ||
                    profile.protocol.contains(filter, ignoreCase = true)
            }
        }
        Store.rankedProfiles(matching)
    }

    val connected = status == TunnelState.Status.CONNECTED || status == TunnelState.Status.CONNECTING

    fun runTests(limit: Int) {
        if (testing) {
            SpeedTester.cancel()
            return
        }
        if (connected) {
            Store.showMessage(context.getString(R.string.servers_test_needs_disconnect))
            return
        }
        val candidates = Store.testCandidates(limit)
        if (candidates.isEmpty()) {
            Store.showMessage(context.getString(R.string.servers_empty))
            return
        }
        scope.launch {
            SpeedTester.testBatch(candidates) { profile, outcome ->
                Store.updateProfile(
                    profile.copy(
                        latencyMs = outcome.latencyMs,
                        speedKbps = outcome.speedKbps,
                        dead = !outcome.ok,
                        testedAt = System.currentTimeMillis(),
                    ),
                )
            }
            Store.showMessage(context.getString(R.string.servers_test_done, candidates.size))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                modifier = Modifier.weight(1f),
                label = { Text(stringResource(R.string.servers_filter)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                enabled = !refreshing,
                onClick = {
                    scope.launch {
                        val count = SubscriptionRepository.updateAll()
                        Store.showMessage(context.getString(R.string.servers_count, count))
                        if (autoTest && count > 0) {
                            runTests(AUTO_TEST_BATCH)
                        }
                    }
                },
            ) {
                if (refreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.servers_refresh))
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { runTests(TEST_BATCH) },
                shape = RoundedCornerShape(14.dp),
            ) {
                if (testing) {
                    Text(stringResource(R.string.servers_test_stop))
                } else {
                    Text(stringResource(R.string.servers_test))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                if (testing) {
                    ProgressBar(
                        fraction = if (testTotal > 0) tested.toFloat() / testTotal else 0f,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.servers_test_progress, tested, testTotal),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.servers_count, visible.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.servers_healthy_only),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = healthyOnly, onCheckedChange = { healthyOnly = it })
        }

        Spacer(Modifier.height(8.dp))

        if (visible.isEmpty()) {
            Text(
                text = stringResource(R.string.servers_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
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
                        onSelect = {
                            Store.setSelected(profile)
                            if (status == TunnelState.Status.CONNECTED) {
                                RahgozarVpnService.reload(context)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerRow(profile: Profile, selected: Boolean, onSelect: () -> Unit) {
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = profile.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = profile.protocol + " · " + profile.server + ":" + profile.port,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = resultLine(profile),
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                )
            }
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
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(3.dp),
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .background(
                    color = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(3.dp),
                ),
        )
    }
}

@Composable
private fun resultLine(profile: Profile): String {
    if (profile.dead) return stringResource(R.string.servers_dead)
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
