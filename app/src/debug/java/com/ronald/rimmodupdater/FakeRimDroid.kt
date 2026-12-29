package com.ronald.rimmodupdater
import android.database.MatrixCursor
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
class FakeRimDroid : DocumentsProvider() {
    private val all = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE, Document.COLUMN_FLAGS)
    override fun onCreate() = true
    override fun queryRoots(p: Array<out String>?) = MatrixCursor(arrayOf("root_id"))
    private fun row(c: MatrixCursor, f: File) { val r = c.newRow(); c.columnNames.forEach { n -> r.add(n, when (n) {
        Document.COLUMN_DOCUMENT_ID -> f.path; Document.COLUMN_DISPLAY_NAME -> f.name
        Document.COLUMN_MIME_TYPE -> if (f.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
        Document.COLUMN_LAST_MODIFIED -> f.lastModified(); Document.COLUMN_SIZE -> f.length(); else -> 0 }) } }
    override fun queryDocument(id: String, p: Array<out String>?) = MatrixCursor(p ?: all).also { row(it, File(id)) }
    override fun queryChildDocuments(id: String, p: Array<out String>?, s: String?) = MatrixCursor(p ?: all).also { c -> File(id).listFiles()?.forEach { row(c, it) } }
    override fun openDocument(id: String, m: String, s: android.os.CancellationSignal?) = ParcelFileDescriptor.open(File(id), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun isChildDocument(a: String, b: String) = b.startsWith("$a/")
}
