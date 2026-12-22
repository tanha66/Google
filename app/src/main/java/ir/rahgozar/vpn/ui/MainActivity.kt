package ir.rahgozar.vpn.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ir.rahgozar.vpn.App
import ir.rahgozar.vpn.CrashLog
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import ir.rahgozar.vpn.R
import ir.rahgozar.vpn.data.Store
import ir.rahgozar.vpn.net.SpeedTester
import ir.rahgozar.vpn.service.RahgozarVpnService
import ir.rahgozar.vpn.service.TunnelState

class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val startupError = (application as? App)?.startupError
        if (startupError != null) {
            showStartupError(startupError)
            return
        }
        enableEdgeToEdge()
        setContent {
            RahgozarTheme {
                RahgozarRoot()
            }
        }
    }

    /** Last resort: the app still opens and hands the trace to the user. */
    private fun showStartupError(error: Throwable) {
        runCatching { CrashLog.file(this).writeText(CrashLog.describe(error)) }
        setContent {
            RahgozarTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.padding(24.dp)) {
                        Text("Rahgozar", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            error.toString(),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, CrashLog.describe(error))
                                }
                                runCatching { startActivity(Intent.createChooser(intent, null)) }
                            },
                        ) {
                            Text("Share")
                        }
                    }
                }
            }
        }
    }

    private companion object {
        /** Reality/QUIC servers measured before a smart connect picks one. */
        const val SMART_TEST_BATCH = 12
    }

    @Composable
    private fun RahgozarRoot() {
        val context = LocalContext.current

        val vpnPermissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                RahgozarVpnService.start(context)
            } else {
                TunnelState.log(context.getString(R.string.error_no_vpn_permission))
                Store.showMessage(context.getString(R.string.error_no_vpn_permission))
            }
        }

        val notificationPermissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { }

        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        RahgozarApp(
            onConnect = {
                Store.showMessage(null)
                if (Store.profiles.value.isEmpty()) {
                    Store.showMessage(context.getString(R.string.error_no_profile))
                } else {
                    val prepareIntent: Intent? = VpnService.prepare(context)
                    if (prepareIntent != null) {
                        vpnPermissionLauncher.launch(prepareIntent)
                    } else {
                        RahgozarVpnService.start(context)
                    }
                }
            },
            onDisconnect = { RahgozarVpnService.stop(context) },
            onSmartConnect = {
                val candidates = Store.survivableCandidates(SMART_TEST_BATCH)
                if (candidates.isEmpty()) {
                    Store.showMessage(context.getString(R.string.smart_no_candidates))
                } else {
                    Store.showMessage(context.getString(R.string.smart_testing, candidates.size))
                    SpeedTester.start(
                        targets = candidates,
                        onResult = { profile, outcome -> SpeedTester.record(profile, outcome) },
                        onFinished = {
                            val best = Store.bestProfile()
                            if (best == null) {
                                Store.showMessage(context.getString(R.string.smart_failed))
                            } else {
                                Store.setSelected(best)
                                val prepareIntent: Intent? = VpnService.prepare(context)
                                if (prepareIntent != null) {
                                    vpnPermissionLauncher.launch(prepareIntent)
                                } else {
                                    RahgozarVpnService.start(context)
                                }
                            }
                        },
                    )
                }
            },
            onLanguageChanged = { recreate() },
        )
    }
}
