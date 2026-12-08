package br.com.capivapp.connect.core

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.InputStream

/** Grava arquivos recebidos em Downloads/CapivaConnect pelo MediaStore (sem permissão de armazenamento). */
object Downloads {
    private const val BUFFER_BYTES = 64 * 1024

    fun mimeOf(filename: String): String {
        val extension = filename.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    /** Cria a entrada pendente; o arquivo só aparece para os outros apps em [publish]. */
    fun create(context: Context, filename: String, mime: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, filename)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/CapivaConnect")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    }

    /** Copia o fluxo para a entrada, avisando quantos bytes foram a cada bloco. */
    fun write(context: Context, uri: Uri, input: InputStream, onBytes: (Int) -> Unit = {}) {
        val output = context.contentResolver.openOutputStream(uri) ?: error("sem saída para $uri")
        output.use {
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                it.write(buffer, 0, read)
                onBytes(read)
            }
        }
    }

    fun publish(context: Context, uri: Uri) {
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
    }

    fun discard(context: Context, uri: Uri) {
        runQuietly { context.contentResolver.delete(uri, null, null) }
    }

    /** Recebe por inteiro ou nada: em caso de erro a entrada some. */
    fun save(context: Context, filename: String, input: InputStream, onBytes: (Int) -> Unit = {}): Uri? {
        val uri = create(context, filename, mimeOf(filename)) ?: return null
        val ok = runCatching {
            write(context, uri, input, onBytes)
            publish(context, uri)
        }.isSuccess
        if (ok) return uri
        discard(context, uri)
        return null
    }

    fun viewIntent(uri: Uri, mime: String?): Intent =
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}
