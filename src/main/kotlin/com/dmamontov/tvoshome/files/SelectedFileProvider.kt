package com.dmamontov.tvoshome

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** Only the last explicitly opened file can be read, with a temporary Android
 * URI grant. There is no translation from request paths to filesystem paths. */
class SelectedFileProvider : ContentProvider() {

    private class Selection(val root: File, val file: File) {
        val uri: Uri
        val type: String?

        init {
            type = typeOf(file.getName())
            uri = Uri.Builder().scheme("content").authority("com.dmamontov.tvoshome.selected")
                .appendPath(UUID.randomUUID().toString()).appendPath(file.getName()).build()
        }
    }

    public override fun onCreate(): Boolean {
        return true
    }

    public override fun getType(uri: Uri): String? {
        val s = find(uri)
        return if (s == null) null else s.type
    }

    public override fun query(uri: Uri, projection: Array<out String>?, where: String?, args: Array<out String>?, sort: String?): Cursor? {
        val s = find(uri)
        if (s == null) return null
        val cols = if (projection == null)
            arrayOf<String>(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        else
            projection
        val cursor = MatrixCursor(cols, 1)
        val row = cursor.newRow()
        for (key in cols) {
            if (OpenableColumns.DISPLAY_NAME == key)
                row.add(s.file.getName())
            else if (OpenableColumns.SIZE == key)
                row.add(s.file.length())
            else
                row.add(null)
        }
        return cursor
    }

    @Throws(FileNotFoundException::class)
    public override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val s = find(uri)
        if (s == null || "r" != mode || !FileTree.inside(s.root, s.file) || !s.file.isFile())
            throw FileNotFoundException()
        return ParcelFileDescriptor.open(s.file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    public override fun insert(uri: Uri, values: ContentValues?): Uri {
        throw UnsupportedOperationException()
    }
    public override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?): Int {
        throw UnsupportedOperationException()
    }
    public override fun delete(uri: Uri, where: String?, args: Array<out String>?): Int {
        throw UnsupportedOperationException()
    }

    companion object {
        @Volatile private var current: Selection? = null

        fun typeOf(name: String): String? {
            val ext = FileTree.extension(name)
            if ("apk" == ext) return "application/vnd.android.package-archive"
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            return if (mime == null) "application/octet-stream" else mime
        }

        fun select(root: File, file: File): Uri {
            val selection = Selection(root, file)
            current = selection
            return selection.uri
        }

        private fun find(uri: Uri): Selection? {
            val s = current
            return if (s != null && s.uri == uri) s else null
        }
    }
}
