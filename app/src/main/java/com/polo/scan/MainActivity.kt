package com.polo.scan

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

@SuppressLint("MissingPermission")
fun loadDevices(ctx: Context): List<BluetoothDevice> =
    (ctx.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices ?: emptySet()).toList()

@SuppressLint("MissingPermission")
@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val elm = remember { Elm() }
    var log by remember { mutableStateOf("Pair your ELM327 in Android Bluetooth settings first (PIN usually 1234 or 0000), ignition ON, then tap it below.\n") }
    var devices by remember { mutableStateOf(listOf<BluetoothDevice>()) }
    var connected by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var rawIn by remember { mutableStateOf("714 77E 222203") }
    fun add(s: String) { log += s + "\n" }

    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) devices = loadDevices(ctx) else log += "Bluetooth permission denied.\n"
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 31) perm.launch(Manifest.permission.BLUETOOTH_CONNECT)
        else devices = loadDevices(ctx)
    }

    fun run(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            try { block() } catch (e: Exception) { add("Error: ${e.message}") }
            busy = false
        }
    }

    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Polo Scan", style = MaterialTheme.typography.headlineSmall)
        if (!connected) {
            devices.forEach { d ->
                OutlinedButton(enabled = !busy, onClick = {
                    run { elm.connect(d); connected = true; add("Connected to ${d.name}") }
                }) { Text(d.name ?: d.address) }
            }
        } else {
            Button(enabled = !busy, onClick = {
                run {
                    add("\n=== Full fault scan ===")
                    for (m in MODS) {
                        add("${m.name}: scanning…")
                        val r = elm.uds(m.tx, m.rx, "1902AF")
                        when {
                            r == null -> add("  no response (module absent or not UDS)")
                            r.startsWith("7F") -> add("  module answered but refused the request ($r)")
                            else -> {
                                val d = decodeDtcs(r)
                                if (d.isEmpty()) add("  no faults") else d.forEach { add("  $it") }
                            }
                        }
                    }
                    add("=== Done ===")
                }
            }) { Text("Scan ALL modules for faults") }

            Button(enabled = !busy, onClick = {
                run {
                    add("\n=== Mileage ===")
                    val a = elm.uds("7E0", "7E8", "01A6")
                    if (a != null && a.startsWith("41A6") && a.length >= 12)
                        add("Engine ECU odometer: %.1f km".format(a.substring(4, 12).toLong(16) / 10.0))
                    else add("Engine ECU: no standard odometer PID")
                    val c = elm.uds("714", "77E", "222203")
                    add("Cluster probe 22 2203 (untested guess), raw reply: ${c ?: "none"}")
                    add("Compare any reply with your dashboard.")
                }
            }) { Text("Read mileage") }

            OutlinedTextField(rawIn, { rawIn = it }, label = { Text("Raw: TX RX HEX  (e.g. 714 77E 222203)") }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(enabled = !busy, onClick = {
                run {
                    val p = rawIn.trim().split(Regex("\\s+"))
                    if (p.size == 3) add("> ${p[2]} → ${elm.uds(p[0], p[1], p[2]) ?: "no response"}")
                    else add("Format: TX RX HEX")
                }
            }) { Text("Send raw request") }
        }
        Text(log, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}
