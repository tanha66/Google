package ir.rahgozar.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.core.Core
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.service.TunnelState
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun HomeScreen(
    status: TunnelState.Status,
    preparing: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onUpdateSources: () -> Unit,
    onSmartConnect: () -> Unit = {},
) {
    val profiles by Store.profiles.collectAsState()
    val selectedId by Store.selectedId.collectAsState()
    val message by TunnelState.message.collectAsState()
    val connectedSince by TunnelState.connectedSince.collectAsState()
    val coreVersion = remember { Core.version() }

    val profile = remember(profiles, selectedId) { profiles.firstOrNull { it.id == selectedId } }

    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connectedSince) {
        while (connectedSince > 0L) {
            now = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val connected = status == TunnelState.Status.CONNECTED
    val busy = status == TunnelState.Status.CONNECTING || status == TunnelState.Status.STOPPING
    val accent = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top,
    ) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            text = stringResource(R.string.app_tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(28.dp))

        Box(
            modifier = Modifier
                .size(196.dp)
                .clip(CircleShape)
                .background(
                    if (connected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                )
                .border(2.dp, accent, CircleShape)
                .clickable(enabled = !busy) { if (connected) onDisconnect() else onConnect() },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = if (connected) Icons.Filled.Lock else Icons.Filled.LockOpen,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(38.dp),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = statusLabel(status),
                    style = MaterialTheme.typography.titleMedium,
                    color = accent,
                )
                if (connected && connectedSince > 0L) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = formatDuration((now - connectedSince).coerceAtLeast(0L)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        Text(
            text = if (connected) stringResource(R.string.action_disconnect) else stringResource(R.string.action_connect),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (!connected) {
            TextButton(onClick = onSmartConnect, enabled = !preparing) {
                Text(stringResource(R.string.home_smart_connect))
            }
        }

        Spacer(Modifier.height(24.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.home_selected),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                if (profile == null) {
                    Text(
                        text = stringResource(R.string.home_no_profile),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = onUpdateSources,
                        enabled = !preparing,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        if (preparing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.home_preparing))
                        } else {
                            Text(stringResource(R.string.home_update_sources))
                        }
                    }
                } else {
                    Text(text = profile.name, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = profile.protocol + " · " + profile.server + ":" + profile.port,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (!message.isNullOrBlank() && status == TunnelState.Status.ERROR) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = message ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.home_core, coreVersion),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.home_hint_github),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun statusLabel(status: TunnelState.Status): String = when (status) {
    TunnelState.Status.CONNECTED -> stringResource(R.string.status_connected)
    TunnelState.Status.CONNECTING -> stringResource(R.string.status_connecting)
    TunnelState.Status.STOPPING -> stringResource(R.string.status_stopping)
    TunnelState.Status.ERROR -> stringResource(R.string.status_error)
    TunnelState.Status.STOPPED -> stringResource(R.string.status_stopped)
}

private fun formatDuration(millis: Long): String {
    val totalSeconds = millis / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
