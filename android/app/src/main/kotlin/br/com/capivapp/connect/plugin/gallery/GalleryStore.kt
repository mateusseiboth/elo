package br.com.capivapp.connect.plugin.gallery

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import java.io.ByteArrayOutputStream
import java.io.InputStream

data class GalleryAlbum(val id: String, val name: String, val count: Int, val coverItemId: String?)

data class GalleryItem(
    val id: String,
    val filename: String,
    val mime: String,
    val takenAt: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long?,
) {
    val isVideo: Boolean
        get() = mime.startsWith("video/")
}

data class GalleryPage(val items: List<GalleryItem>, val hasMore: Boolean)

/**
 * Fotos e vídeos do celular pelo MediaStore. `takenAt` é a data da foto ou, sem ela, a da última
 * modificação; a paginação usa esse valor (`before`), nunca deslocamento.
 */
class GalleryStore(private val context: Context) {
    private val resolver = context.contentResolver
    private val filesUri: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
    private val mediaFilter = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (" +
        "${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"

    private class Row(val id: Long, val bucketId: String, val bucketName: String, val takenAt: Long)

    private fun readRows(albumId: String?): List<Row> {
        val selection = mediaFilter + albumId?.let { " AND ${MediaStore.MediaColumns.BUCKET_ID} = ?" }.orEmpty()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
        )
        return resolver.query(filesUri, projection, selection, albumId?.let { arrayOf(it) }, null)?.use { cursor ->
            generateSequence { cursor.takeIf { it.moveToNext() }?.let(::toRow) }.toList()
        }.orEmpty().sortedWith(compareByDescending<Row> { it.takenAt }.thenByDescending { it.id })
    }

    private fun toRow(cursor: Cursor): Row {
        val taken = cursor.getLong(3).takeIf { !cursor.isNull(3) && it > 0 } ?: (cursor.getLong(4) * 1000)
        return Row(cursor.getLong(0), cursor.getString(1).orEmpty(), cursor.getString(2) ?: "", taken)
    }

    fun findAlbums(): List<GalleryAlbum> = readRows(null)
        .groupBy { it.bucketId }
        .map { (bucket, rows) -> GalleryAlbum(bucket, rows.first().bucketName.ifEmpty { bucket }, rows.size, rows.first().id.toString()) }
        .sortedByDescending { it.count }

    fun findItems(albumId: String?, before: Long?, limit: Int): GalleryPage {
        val candidates = readRows(albumId).filter { before == null || it.takenAt < before }
        val page = candidates.take(limit)
        return GalleryPage(page.mapNotNull { findItem(it.id, it.takenAt) }, candidates.size > limit)
    }

    /** Itens adicionados depois de `sinceSeconds` (coluna DATE_ADDED, em segundos). */
    fun findAddedSince(sinceSeconds: Long): List<Long> {
        val selection = "$mediaFilter AND ${MediaStore.MediaColumns.DATE_ADDED} > ?"
        return resolver.query(filesUri, arrayOf(MediaStore.MediaColumns._ID), selection, arrayOf(sinceSeconds.toString()), null)?.use { cursor ->
            generateSequence { cursor.takeIf { it.moveToNext() }?.getLong(0) }.toList()
        }.orEmpty()
    }

    fun findItem(id: Long, takenAt: Long? = null): GalleryItem? {
        val projection = arrayOf(
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.DURATION,
        )
        return resolver.query(ContentUris.withAppendedId(filesUri, id), projection, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val mime = cursor.getString(1) ?: "application/octet-stream"
            GalleryItem(
                id = id.toString(),
                filename = cursor.getString(0) ?: "item_$id",
                mime = mime,
                takenAt = takenAt ?: (cursor.getLong(2).takeIf { it > 0 } ?: (cursor.getLong(3) * 1000)),
                size = cursor.getLong(4),
                width = cursor.getInt(5),
                height = cursor.getInt(6),
                durationMs = cursor.getLong(7).takeIf { mime.startsWith("video/") && it > 0 },
            )
        }
    }

    /** URI própria do tipo (imagem ou vídeo): é a que gera miniatura. */
    private fun contentUriOf(item: GalleryItem): Uri {
        val base = if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return ContentUris.withAppendedId(base, item.id.toLong())
    }

    fun readThumbnail(item: GalleryItem, size: Int): ByteArray {
        val bitmap = resolver.loadThumbnail(contentUriOf(item), Size(size, size), null)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, it) }.toByteArray()
    }

    fun openFile(item: GalleryItem): InputStream? = resolver.openInputStream(contentUriOf(item))

    private companion object {
        const val THUMBNAIL_QUALITY = 80
    }
}
