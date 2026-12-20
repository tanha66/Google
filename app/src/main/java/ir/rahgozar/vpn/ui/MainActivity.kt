package ir.rahgozar.vpn.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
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
import ir.rahgozar.vpn.service.RahgozarVpnService
import ir.rahgozar.vpn.service.TunnelState

class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RahgozarTheme {
                RahgozarRoot()
            }
        }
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
                if (Store.selectedProfile() == null) {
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
            onLanguageChanged = { recreate() },
        )
    }
}
