package br.com.capivapp.connect.link

import br.com.capivapp.connect.core.runQuietly
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket

object SocketTuning {
    private const val TAG = "Elo/Socket"

    // Valores do Linux; nem todos estão em OsConstants.
    private const val TCP_KEEPIDLE = 4
    private const val TCP_KEEPINTVL = 5
    private const val TCP_KEEPCNT = 6
    private const val TCP_USER_TIMEOUT = 18

    /** Detecta conexão morta em cerca de 60 s em vez das 2 h padrão do sistema. */
    fun enableKeepAlive(socket: Socket) {
        runCatching {
            socket.keepAlive = true
            socket.tcpNoDelay = true
            ParcelFileDescriptor.fromSocket(socket).use { pfd ->
                val fd = pfd.fileDescriptor
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPIDLE, 30)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPINTVL, 10)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPCNT, 3)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_USER_TIMEOUT, 60_000)
            }
        }.onFailure { Log.w(TAG, "keepalive não configurado", it) }
    }

    /** Primeira porta livre no intervalo. */
    fun openServerSocket(ports: IntRange): ServerSocket {
        var lastError: IOException? = null
        for (port in ports) {
            try {
                return ServerSocket(port)
            } catch (error: IOException) {
                lastError = error
            }
        }
        throw lastError ?: IOException("nenhuma porta livre em $ports")
    }
}

fun java.io.Closeable.closeQuietly() {
    runQuietly { close() }
}
