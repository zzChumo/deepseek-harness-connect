package android.database

import java.io.Closeable

/** The cursor methods the file pickers use; desktop URIs are plain files, so this is a small slice. */
interface Cursor : Closeable {
    fun moveToFirst(): Boolean
    fun getColumnIndex(columnName: String): Int
    fun getString(columnIndex: Int): String?
    fun getLong(columnIndex: Int): Long
    fun isNull(columnIndex: Int): Boolean
}
