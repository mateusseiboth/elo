package br.com.capivapp.connect.plugin.telephony

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.util.Base64
import androidx.core.content.ContextCompat

data class Contact(val name: String?, val photoBase64: String?)

/** Nome e foto do contato a partir do número, quando há permissão de contatos. */
object ContactLookup {
    fun find(context: Context, number: String?): Contact {
        if (number.isNullOrEmpty() || !hasPermission(context)) return Contact(null, null)
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_ID)
        return runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use Contact(null, null)
                val photoId = cursor.getLong(1).takeIf { !cursor.isNull(1) && it > 0 }
                Contact(cursor.getString(0), photoId?.let { readPhoto(context, it) })
            }
        }.getOrNull() ?: Contact(null, null)
    }

    fun findName(context: Context, number: String?): String? = find(context, number).name

    private fun readPhoto(context: Context, photoId: Long): String? {
        val uri = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, photoId)
        return context.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Photo.PHOTO), null, null, null)?.use { cursor ->
            cursor.takeIf { it.moveToFirst() }?.getBlob(0)?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        }
    }

    private fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
}
