package org.imdtv.iptvtv.player.timeshift

import android.os.StatFs
import java.io.*
import org.imdtv.iptvtv.recording.*

internal const val RESERVE_BYTES = 450L shl 20
internal interface TimeshiftStorage : Closeable {
    fun output(name: String): OutputStream
    fun input(name: String, offset: Long): InputStream
    fun delete(name: String)
    fun freeBytes(): Long
}
internal class LocalTimeshiftStorage(root: File, id: String,
    private val available: (File) -> Long = { StatFs(it.path).availableBytes }) : TimeshiftStorage {
    private val directory: File
    init {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        check(root.mkdirs() || root.isDirectory)
        directory = File(root, id)
        check(directory.mkdir())
        if (freeBytes() < RESERVE_BYTES) { directory.delete(); throw IOException("reserve") }
    }
    private fun file(name: String): File {
        require(name.matches(Regex("[0-9]+\\.ts")))
        return File(directory, name)
    }
    override fun output(name: String): OutputStream = FileOutputStream(file(name))
    override fun input(name: String, offset: Long): InputStream {
        val f = RandomAccessFile(file(name), "r")
        try { f.seek(offset) } catch (e: Exception) { f.close(); throw e }
        return object : InputStream() {
            override fun read() = f.read()
            override fun read(b: ByteArray, off: Int, len: Int) = f.read(b, off, len)
            override fun close() = f.close()
        }
    }
    override fun delete(name: String) { val f = file(name); check(!f.exists() || f.delete()) }
    override fun freeBytes() = available(directory)
    override fun close() { check(directory.deleteRecursively()) }
    companion object {
        fun cleanup(root: File) {
            root.listFiles()?.filter { it.name.matches(Regex("[a-f0-9-]{36}")) }?.forEach {
                // Never follow an unexpected symlink outside this app-owned directory.
                check(it.canonicalFile.parentFile == root.canonicalFile)
                check(it.deleteRecursively())
            }
        }
    }
}
internal class SmbTimeshiftStorage(private val session: TimeshiftSmbIo) : TimeshiftStorage {
    constructor(settings: SmbSettings, id: String) : this(TimeshiftSmbSession(settings, id))
    override fun output(name: String) = session.output(name)
    override fun input(name: String, offset: Long) = session.input(name, offset)
    override fun delete(name: String) = session.delete(name)
    override fun freeBytes() = session.freeBytes()
    override fun close() = session.close()
}
