package br.com.capivapp.connect.stream

import br.com.capivapp.connect.core.runQuietly
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import android.view.Surface
import kotlin.concurrent.thread

/**
 * Encoder H.264 com entrada por `Surface`. A saída do MediaCodec do Android já vem em Annex-B
 * (com `00 00 00 01`); repetimos SPS/PPS antes de cada quadro chave para quem entrar no meio.
 */
class H264Encoder(
    val width: Int,
    val height: Int,
    private val fps: Int,
    private val bitrate: Int,
    private val output: StreamPipe,
) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    lateinit var inputSurface: Surface
        private set
    @Volatile private var running = false
    private var config: ByteArray? = null
    private var waitingForKeyFrame = false

    fun start() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // Repete o último quadro quando a imagem não muda, para o outro lado não congelar.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps.coerceAtLeast(1))
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = codec.createInputSurface()
        codec.start()
        running = true
        thread(name = "elo-h264", isDaemon = true) { drainLoop() }
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        try {
            while (running && !output.isClosed) {
                val index = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                if (index < 0) continue
                val buffer = codec.getOutputBuffer(index)
                val bytes = ByteArray(info.size).also { buffer?.position(info.offset); buffer?.get(it) }
                codec.releaseOutputBuffer(index, false)
                deliver(bytes, info.flags)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } catch (error: IllegalStateException) {
            Log.i(TAG, "encoder parado: ${error.message}")
        }
    }

    private fun deliver(bytes: ByteArray, flags: Int) {
        if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
            config = bytes
            output.offer(bytes, isKeyFrame = true)
            return
        }
        val isKey = flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        // Depois de um descarte, os quadros seguintes dependem do que sumiu: espera o próximo chave.
        if (waitingForKeyFrame && !isKey) return
        val block = if (isKey) (config ?: ByteArray(0)) + bytes else bytes
        waitingForKeyFrame = !output.offer(block, isKey)
        if (waitingForKeyFrame) requestKeyFrame()
    }

    fun requestKeyFrame() {
        runQuietly { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    fun stop() {
        if (!running) return
        running = false
        runQuietly { codec.signalEndOfInputStream() }
        runQuietly { codec.stop() }
        runQuietly { codec.release() }
        runQuietly { inputSurface.release() }
        output.close()
    }

    private companion object {
        const val TAG = "Elo/H264"
        const val DEQUEUE_TIMEOUT_US = 100_000L
    }
}
