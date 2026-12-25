package com.museai.container

import android.content.Context
import android.net.Uri
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.BadConfigException
import com.wireguard.config.Config
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** VPN WireGuard per akun. Hanya satu terowongan aktif, dan hanya untuk trafik aplikasi ini. */
object AccountVpn {
    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()
    private var backend: GoBackend? = null

    @Volatile
    var isUp = false
        private set

    /** Dipanggil saat terowongan mati, termasuk ketika dicabut sistem. */
    @Volatile
    var onDown: (() -> Unit)? = null

    private val tunnel = object : Tunnel {
        override fun getName() = "muse"
        override fun onStateChange(newState: Tunnel.State) {
            isUp = newState == Tunnel.State.UP
            if (!isUp) onDown?.invoke()
        }
    }

    private fun backend(context: Context) =
        backend ?: GoBackend(context.applicationContext).also { backend = it }

    private fun file(context: Context, accountId: String): File =
        File(File(context.noBackupFilesDir, "vpn").apply { mkdirs() }, "$accountId.conf")

    fun has(context: Context, accountId: String) = file(context, accountId).exists()

    fun remove(context: Context, accountId: String) {
        file(context, accountId).delete()
    }

    /** Simpan file .conf untuk satu akun. Gagal kalau isinya bukan config WireGuard. */
    fun import(context: Context, accountId: String, uri: Uri): Result<Unit> = runCatching {
        val text = context.contentResolver.openInputStream(uri)!!.use { it.bufferedReader().readText() }
        parse(context, text)
        file(context, accountId).writeText(text)
    }

    private val knownKeys = setOf(
        "privatekey", "address", "dns", "mtu", "listenport",
        "publickey", "presharedkey", "allowedips", "endpoint", "persistentkeepalive"
    )

    private fun parse(context: Context, text: String): Config {
        // Buang BOM, komentar, dan baris yang tidak dikenal parser WireGuard
        val lines = text.removePrefix("\uFEFF").lines()
            .map { it.substringBefore('#').trim() }
            .filter {
                it.startsWith("[") ||
                    ('=' in it && it.substringBefore('=').trim().lowercase() in knownKeys)
            }
            .toMutableList()
        val start = lines.indexOfFirst { it.equals("[Interface]", ignoreCase = true) }
        require(start >= 0) { "bagian [Interface] tidak ada, ini bukan file .conf WireGuard" }
        lines.add(start + 1, "IncludedApplications = ${context.packageName}")
        return Config.parse(lines.joinToString("\n").byteInputStream())
    }

    /** Sebab gagal tanpa menampilkan isi file (ada private key di dalamnya). */
    fun reason(error: Throwable): String =
        if (error is BadConfigException) {
            "${error.section.name} ${error.location.name}: ${error.reason.name}"
        } else {
            error.message ?: error.javaClass.simpleName
        }

    suspend fun up(context: Context, accountId: String): Result<Unit> = withContext(dispatcher) {
        runCatching<Unit> {
            val config = parse(context, file(context, accountId).readText())
            backend(context).setState(tunnel, Tunnel.State.UP, config)
            isUp = true
        }
    }

    /** Tanya Cloudflare: dari IP dan negara mana trafik aplikasi ini terlihat. */
    suspend fun checkLocation(): String = withContext(Dispatchers.IO) {
        repeat(3) {
            val result = runCatching {
                val conn = URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.useCaches = false
                try {
                    val info = conn.inputStream.bufferedReader().readLines()
                        .associate { it.substringBefore('=') to it.substringAfter('=') }
                    val country = info.getValue("loc")
                    val verdict = if (country == "US") "Sudah lewat US." else "BUKAN US."
                    "IP: ${info.getValue("ip")}\nNegara: $country\n$verdict"
                } finally {
                    conn.disconnect()
                }
            }
            result.getOrNull()?.let { return@withContext it }
            delay(1500)
        }
        "IP tidak bisa dicek. VPN menyala tapi server belum merespons, coba server lain."
    }

    suspend fun down(context: Context) = withContext(dispatcher) { downNow(context) }

    fun downAsync(context: Context) {
        val app = context.applicationContext
        executor.execute { downNow(app) }
    }

    private fun downNow(context: Context) {
        if (!isUp) return
        runCatching { backend(context).setState(tunnel, Tunnel.State.DOWN, null) }
        isUp = false
    }
}
