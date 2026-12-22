package ir.rahgozar.vpn.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_home)) },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Filled.List, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_servers)) },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_sources)) },
                )
                NavigationBarItem(
                    selected = tab == 3,
                    onClick = { tab = 3 },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_settings)) },
                )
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
