package ir.rahgozar.vpn.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Observable state of the tunnel, shared between the service and the UI.
 */
object TunnelState {

    enum class Status { STOPPED, CONNECTING, CONNECTED, STOPPING, ERROR }

    private val _status = MutableStateFlow(Status.STOPPED)
    val status = _status.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()

    private val _connectedSince = MutableStateFlow(0L)
    val connectedSince = _connectedSince.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs = _logs.asStateFlow()

    /** Loopback SOCKS port of the running tunnel, 0 when it is not up. */
    private val _socksPort = MutableStateFlow(0)
    val socksPort = _socksPort.asStateFlow()

    fun setSocksPort(port: Int) {
        _socksPort.value = port
    }

    fun setStatus(value: Status, message: String? = null) {
        _status.value = value
        _message.value = message
        when (value) {
            Status.CONNECTED -> {
                if (_connectedSince.value == 0L) _connectedSince.value = System.currentTimeMillis()
            }

            Status.STOPPED, Status.ERROR -> _connectedSince.value = 0L
            else -> Unit
        }
    }

    fun log(line: String) {
        if (line.isBlank()) return
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _logs.value = (_logs.value + "[$stamp] $line").takeLast(300)
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }
}
