package br.com.capivapp.connect.link

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

class LineTooLongException : IOException("linha grande demais")

/**
 * Lê uma linha terminada em `\n`, sem passar de [maxBytes]. Lê byte a byte do fluxo recebido:
 * quem quiser desempenho passa um `BufferedInputStream` que vive o mesmo tempo que o socket.
 */
fun InputStream.readLineBounded(maxBytes: Int): String {
    val buffer = ByteArrayOutputStream()
    while (true) {
        val byte = read()
        if (byte == -1) throw EOFException("conexão encerrada")
        if (byte == '\n'.code) return buffer.toString(Charsets.UTF_8.name())
        if (buffer.size() >= maxBytes) {
            skipUntilNewline()
            throw LineTooLongException()
        }
        buffer.write(byte)
    }
}

private fun InputStream.skipUntilNewline() {
    while (true) {
        val byte = read()
        if (byte == -1 || byte == '\n'.code) return
    }
}
