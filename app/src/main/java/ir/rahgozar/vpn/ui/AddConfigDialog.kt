package ir.rahgozar.vpn.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.net.LinkParser
import ir.rahgozar.vpn.net.SubscriptionFetcher
import ir.rahgozar.vpn.net.SubscriptionRepository
import kotlinx.coroutines.launch

/**
 * One box for both kinds of input: a channel to follow, or a config the user
 * already has. Channels become a source, configs become servers.
 */
@Composable
fun AddConfigDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sources_add)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.sources_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.sources_url)) },
                    minLines = 3,
                    maxLines = 8,
                )
                TextButton(
                    onClick = {
                        val clip = clipboard.getText()?.toString().orEmpty()
                        if (clip.isNotBlank()) text = clip
                    },
                ) {
                    Text(stringResource(R.string.sources_paste))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank() && !busy,
                onClick = {
                    val value = SubscriptionFetcher.clean(text).trim()
                    val channel = value.startsWith("@") ||
                        value.contains("t.me/") ||
                        value.contains("telegram.me/")
                    busy = true
                    scope.launch {
                        val message = when {
                            channel -> {
                                if (Store.addSource("", value)) {
                                    context.getString(R.string.sources_channel_added)
                                } else {
                                    context.getString(R.string.sources_exists)
                                }
                            }

                            else -> {
                                val added = SubscriptionRepository.importLinks(value)
                                if (added > 0) {
                                    context.getString(R.string.sources_imported, added)
                                } else {
                                    context.getString(
                                        R.string.error_unsupported_link,
                                        value.take(40),
                                    )
                                }
                            }
                        }
                        busy = false
                        Store.showMessage(message)
                        onDismiss()
                    }
                },
            ) {
                Text(stringResource(R.string.sources_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.sources_cancel))
            }
        },
    )
}

/** True when the text holds something this dialog can import. */
fun looksImportable(text: String): Boolean {
    val value = SubscriptionFetcher.clean(text).trim()
    if (value.isEmpty()) return false
    if (value.startsWith("@")) return true
    if (value.contains("t.me/") || value.contains("telegram.me/")) return true
    return value.lineSequence().any { LinkParser.isSupported(it.trim()) }
}
