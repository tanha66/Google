package ir.rahgozar.vpn.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.data.Source
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.net.LinkParser
import ir.rahgozar.vpn.net.SubscriptionRepository
import kotlinx.coroutines.launch

@Composable
fun SourcesScreen() {
    val sources by Store.sources.collectAsState()
    val refreshing by Store.refreshing.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var showDialog by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = !refreshing,
                onClick = {
                    scope.launch {
                        val count = SubscriptionRepository.updateAll()
                        Store.showMessage(context.getString(R.string.servers_count, count))
                    }
                },
            ) {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.sources_updating))
                } else {
                    Text(stringResource(R.string.sources_update))
                }
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = { showDialog = true }) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.sources_add))
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.sources_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    val added = Store.restoreBootstrap()
                    Store.showMessage(
                        if (added > 0) {
                            context.getString(R.string.sources_shipped_added, added)
                        } else {
                            context.getString(R.string.sources_shipped_none)
                        },
                    )
                },
            ) {
                Text(stringResource(R.string.sources_shipped), style = MaterialTheme.typography.labelSmall)
            }
        }
        Spacer(Modifier.height(12.dp))

        if (sources.isEmpty()) {
            Text(
                text = stringResource(R.string.sources_empty),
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
                items(items = sources, key = { it.id }) { source ->
                    SourceRow(
                        source = source,
                        onToggle = { enabled -> Store.setSourceEnabled(source, enabled) },
                        onDelete = { Store.removeSource(source) },
                    )
                }
            }
        }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(R.string.sources_add)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.sources_name)) },
                        singleLine = true,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text(stringResource(R.string.sources_url)) },
                        minLines = 3,
                        maxLines = 6,
                    )
                    TextButton(
                        onClick = {
                            val clip = clipboard.getText()?.toString()?.trim().orEmpty()
                            if (clip.isNotEmpty()) url = clip
                        },
                    ) {
                        Text(stringResource(R.string.sources_paste))
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = url.isNotBlank(),
                    onClick = {
                        val value = url.trim()
                        val isChannel = value.startsWith("@") ||
                            value.contains("t.me/") ||
                            value.contains("telegram.me/")
                        val hasConfig = LinkParser.isSupported(value) ||
                            value.lineSequence().any { LinkParser.isSupported(it.trim()) }
                        when {
                            isChannel -> {
                                val added = Store.addSource(name.trim(), value)
                                Store.showMessage(
                                    context.getString(
                                        if (added) R.string.sources_channel_added else R.string.sources_exists,
                                    ),
                                )
                            }

                            hasConfig -> scope.launch {
                                val added = SubscriptionRepository.importLinks(value)
                                Store.showMessage(
                                    if (added > 0) {
                                        context.getString(R.string.sources_imported, added)
                                    } else {
                                        context.getString(R.string.error_unsupported_link, value.take(40))
                                    },
                                )
                            }

                            else -> {
                                val added = Store.addSource(name.trim(), value)
                                Store.showMessage(
                                    context.getString(
                                        if (added) R.string.sources_added else R.string.sources_exists,
                                    ),
                                )
                            }
                        }
                        name = ""
                        url = ""
                        showDialog = false
                    },
                ) {
                    Text(stringResource(R.string.sources_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.sources_cancel))
                }
            },
        )
    }
}

/** A reset mid-answer means the network cut the channel, not that it is empty. */
private fun friendlyError(raw: String): String = if (
    raw.contains("end of stream", true) ||
    raw.contains("reset", true) ||
    raw.contains("closed", true) ||
    raw.contains("timeout", true)
) {
    "شبکه این آدرس را می‌بندد — اول با یکی از سرورهای همراه برنامه وصل شو، سپس به‌روزرسانی کن"
} else {
    raw
}

@Composable
private fun SourceRow(source: Source, onToggle: (Boolean) -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = source.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = source.url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
                Spacer(Modifier.height(4.dp))
                val status = when {
                    source.lastError != null -> context.getString(
                        R.string.sources_error,
                        friendlyError(source.lastError),
                    )
                    source.lastCount > 0 ->
                        context.getString(R.string.sources_result, source.lastCount, source.name)

                    source.lastCount == 0 -> context.getString(R.string.sources_result_none)
                    else -> ""
                }
                if (status.isNotEmpty()) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (source.lastError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            Switch(checked = source.enabled, onCheckedChange = onToggle)
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.sources_remove),
                )
            }
        }
    }
}
