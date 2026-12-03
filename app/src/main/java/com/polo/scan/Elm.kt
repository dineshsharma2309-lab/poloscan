package com.polo.scan

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

data class Mod(val name: String, val tx: String, val rx: String)

// Common VW UDS-over-CAN addresses. Modules your car doesn't have (or that
// only speak the older TP2.0 protocol) simply won't answer and are skipped.
val MODS = listOf(
    Mod("Engine", "7E0", "7E8"),
    Mod("Transmission", "7E1", "7E9"),
    Mod("Gateway", "710", "77A"),
    Mod("Steering", "712", "77C"),
    Mod("ABS", "713", "77D"),
    Mod("Instrument cluster", "714", "77E"),
    Mod("Airbag", "715", "77F"),
    Mod("Body / comfort", "70E", "778"),
)

class Elm {
    private var sock: BluetoothSocket? = null
    private var inp: InputStream? = null
    private var out: OutputStream? = null

    @SuppressLint("MissingPermission")
    suspend fun connect(d: BluetoothDevice) = withContext(Dispatchers.IO) {
        val s = d.createRfcommSocketToServiceRecord(
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        )
        s.connect()
        sock = s; inp = s.inputStream; out = s.outputStream
        // echo off, linefeeds off, spaces off, headers off, CAN 11bit 500k, auto flow control
        for (c in listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP6", "ATCAF1", "ATAT1", "ATSTFF")) raw(c, 5000)
    }

    suspend fun raw(cmd: String, timeout: Long = 4000): String = withContext(Dispatchers.IO) {
        val o = out ?: return@withContext ""
        val i = inp ?: return@withContext ""
        while (i.available() > 0) i.read()
        o.write((cmd + "\r").toByteArray()); o.flush()
        val sb = StringBuilder()
        val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) {
            if (i.available() > 0) {
                val ch = i.read().toChar()
                if (ch == '>') break
                sb.append(ch)
            } else delay(10)
        }
        sb.toString().trim()
    }

    /** Send one diagnostic request to one module. Returns hex string or null if no answer. */
    suspend fun uds(tx: String, rx: String, hex: String): String? {
        raw("ATSH$tx"); raw("ATCRA$rx")
        val r = raw(hex, 4000)
        raw("ATAR")
        return clean(r)
    }

    private fun clean(r: String): String? {
        val ls = r.split('\r', '\n').map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("SEARCHING") }
        if (ls.isEmpty() || ls.any { it.contains("NO DATA") || it.contains("ERROR") || it.contains("UNABLE") || it.contains("?") }) return null
        val multi = ls.any { it.contains(':') }
        val s = if (multi) ls.filter { it.contains(':') }.joinToString("") { it.substringAfter(':') }
        else ls.joinToString("")
        return s.replace(" ", "").uppercase()
    }

    fun close() { try { sock?.close() } catch (_: Exception) {} }
}

/** Decode a UDS 0x19 02 response into readable lines. */
fun decodeDtcs(resp: String): List<String> {
    if (!resp.startsWith("5902") || resp.length < 6) return emptyList()
    val bytes = resp.drop(6).chunked(2).mapNotNull { it.toIntOrNull(16) }
    return bytes.chunked(4).filter { it.size == 4 }.map { q ->
        val a = q[0]; val b = q[1]; val c = q[2]; val st = q[3]
        val t = "PCBU"[(a shr 6) and 3]
        "%c%d%X%X%X  (fault type %02X, status %02X)".format(t, (a shr 4) and 3, a and 15, b shr 4, b and 15, c, st)
    }
}
