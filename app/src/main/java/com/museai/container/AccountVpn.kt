package com.museai.container

import android.content.Context
import android.net.Uri
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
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

    private fun parse(context: Context, text: String): Config {
        val lines = text.lines()
            .filterNot {
                val key = it.substringBefore('=').trim().lowercase()
                key == "includedapplications" || key == "excludedapplications"
            }
            .toMutableList()
        val start = lines.indexOfFirst { it.trim().equals("[Interface]", ignoreCase = true) }
        require(start >= 0) { "Bagian [Interface] tidak ada" }
        lines.add(start + 1, "IncludedApplications = ${context.packageName}")
        return Config.parse(lines.joinToString("\n").byteInputStream())
    }

    suspend fun up(context: Context, accountId: String): Result<Unit> = withContext(dispatcher) {
        runCatching<Unit> {
            val config = parse(context, file(context, accountId).readText())
            backend(context).setState(tunnel, Tunnel.State.UP, config)
            isUp = true
        }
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
