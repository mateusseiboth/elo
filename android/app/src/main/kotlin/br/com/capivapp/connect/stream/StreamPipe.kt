package br.com.capivapp.connect.stream

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ponte entre o encoder (que produz blocos) e o payload `-1` (que lê um `InputStream`).
 * Se a rede atrasar, a fila enche e os quadros que não são chave são descartados.
 */
class StreamPipe(private val capacity: Int = 90) : InputStream() {
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val closed = AtomicBoolean(false)
    private var current: ByteArray? = null
    private var offset = 0

    val isClosed: Boolean
        get() = closed.get()

    /** Devolve falso se o bloco foi descartado (fila cheia e não era quadro chave). */
    fun offer(block: ByteArray, isKeyFrame: Boolean): Boolean {
        if (closed.get()) return false
        if (queue.size >= capacity && !isKeyFrame) return false
        queue.offer(block)
        return true
    }

    override fun read(): Int {
        val buffer = ByteArray(1)
        return if (read(buffer, 0, 1) < 0) -1 else buffer[0].toInt() and 0xFF
    }

    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
        val block = nextBlock() ?: return -1
        val count = minOf(len, block.size - offset)
        System.arraycopy(block, offset, buffer, off, count)
        offset += count
        if (offset >= block.size) current = null
        return count
    }

    private fun nextBlock(): ByteArray? {
        current?.let { return it }
        while (true) {
            val block = queue.poll(POLL_MS, TimeUnit.MILLISECONDS)
            if (block != null) {
                current = block
                offset = 0
                return block
            }
            if (closed.get()) return null
        }
    }

    override fun close() {
        closed.set(true)
    }

    fun failIfClosed() {
        if (closed.get()) throw IOException("fluxo encerrado")
    }

    private companion object {
        const val POLL_MS = 200L
    }
}
