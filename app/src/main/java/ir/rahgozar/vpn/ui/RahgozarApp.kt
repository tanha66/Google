package ir.rahgozar.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.net.SpeedTester
import ir.rahgozar.vpn.net.SubscriptionRepository
import ir.rahgozar.vpn.service.TunnelState
import kotlinx.coroutines.launch

private const val FIRST_RUN_TEST_BATCH = 24

@Composable
fun RahgozarApp(
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onLanguageChanged: () -> Unit,
    onSmartConnect: () -> Unit = {},
) {
    var tab by remember { mutableStateOf(0) }
    val status by TunnelState.status.collectAsState()
    val notice by Store.lastMessage.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }

    val context = LocalContext.current

    suspend fun loadServers() {
        if (Store.refreshing.value) return
        preparing = true
        try {
            val count = SubscriptionRepository.updateAll()
            Store.showMessage(context.getString(R.string.servers_count, count))
            if (count > 0 && Store.autoTest.value) {
                SpeedTester.testBatch(Store.testCandidates(FIRST_RUN_TEST_BATCH)) { profile, outcome ->
                    SpeedTester.record(profile, outcome)
                }
            }
            // Nothing selected yet: pick the best measured server so the home
            // screen is ready for a single tap.
            if (count > 0 && Store.selectedProfile() == null) {
                Store.bestProfile()?.let { Store.setSelected(it) }
            }
        } catch (t: Throwable) {
            Store.showMessage(t.message ?: t.javaClass.simpleName)
        } finally {
            preparing = false
        }
    }

    LaunchedEffect(Unit) {
        // A fresh install has no servers yet: pull the built-in lists once and
        // measure a few of them, so the first "Connect" has a real candidate.
        if (Store.profiles.value.isEmpty() && Store.sources.value.any { it.enabled }) {
            loadServers()
        }
    }

    LaunchedEffect(notice) {
        if (!notice.isNullOrBlank()) {
            snackbarHostState.showSnackbar(notice!!)
            Store.showMessage(null)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Surface(
                color = CardSurface,
                shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                tonalElevation = 0.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NavItem(0, Icons.Filled.Home, stringResource(R.string.tab_home), tab) { tab = it }
                    NavItem(1, Icons.Filled.List, stringResource(R.string.tab_servers), tab) { tab = it }
                    NavItem(2, Icons.Filled.Refresh, stringResource(R.string.tab_sources), tab) { tab = it }
                    NavItem(3, Icons.Filled.Settings, stringResource(R.string.tab_settings), tab) { tab = it }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (tab) {
                0 -> HomeScreen(
                    status = status,
                    preparing = preparing,
                    onConnect = onConnect,
                    onDisconnect = onDisconnect,
                    onUpdateSources = { scope.launch { loadServers() } },
                    onSmartConnect = onSmartConnect,
                )

                1 -> ServersScreen(onConnect = onConnect)
                2 -> SourcesScreen()
                else -> SettingsScreen(onLanguageChanged = onLanguageChanged)
            }
        }
    }
}

/** One tab: a glowing pill behind the icon when it is the open one. */
@Composable
private fun NavItem(
    index: Int,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    current: Int,
    onSelect: (Int) -> Unit,
) {
    val active = index == current
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable { onSelect(index) }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (active) Neon.copy(alpha = 0.20f) else androidx.compose.ui.graphics.Color.Transparent)
                .padding(horizontal = 18.dp, vertical = 6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) Neon else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) Neon else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            modifier = Modifier
                .padding(top = 3.dp)
                .width(22.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (active) Neon else androidx.compose.ui.graphics.Color.Transparent),
        )
    }
}
