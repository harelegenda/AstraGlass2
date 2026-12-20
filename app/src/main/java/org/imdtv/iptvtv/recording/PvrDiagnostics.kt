package org.imdtv.iptvtv.recording

import java.io.File

internal object PvrDiagnostics {
    private var files: List<File> = emptyList()

    @Synchronized fun init(dir: File, externalDir: File? = null) {
        files = listOfNotNull(dir, externalDir).distinct().map { File(it, "pvr_diagnostics.log") }
        // Seed the external mirror so earlier internal events remain accessible too.
        if (externalDir != null) runCatching {
            val internal = files.first()
            val external = File(externalDir, "pvr_diagnostics.log")
            if (internal.isFile && !external.exists()) internal.copyTo(external)
            val old = File(dir, "pvr_diagnostics.log.1")
            val mirrorOld = File(externalDir, old.name)
            if (old.isFile && !mirrorOld.exists()) old.copyTo(mirrorOld)
        }
    }

    @Synchronized fun event(message: String) {
        val line = "${System.currentTimeMillis()} ${message.take(512)}\n"
        files.forEach { f -> runCatching {
            if (f.length() > 128 * 1024) {
                val old = File(f.parentFile, "pvr_diagnostics.log.1")
                old.delete()
                f.renameTo(old)
            }
            f.appendText(line)
        } }
    }

    // Only allowlisted descriptions: exception messages can contain URLs or credentials.
    fun describe(e: Throwable): String {
        val causes = generateSequence(e) { it.cause }.take(16).toList()
        val codes = causes.filterIsInstance<com.hierynomus.mssmb2.SMBApiException>()
            .map { it.statusCode }.distinct().map { code ->
                val name = when (code) {
                    0xC00000B5L -> "STATUS_IO_TIMEOUT"
                    0xC00000C9L -> "STATUS_NETWORK_NAME_DELETED"
                    0xC000007FL -> "STATUS_DISK_FULL"
                    0xC0000022L -> "STATUS_ACCESS_DENIED"
                    0xC000006DL -> "STATUS_LOGON_FAILURE"
                    else -> "SMB_STATUS"
                }
                "$name (0x${code.toString(16).uppercase()})"
            }
        val detail = when {
            causes.any { it is PvrSpoolLimitException } -> "PVR spool limit reached (128 MiB)"
            causes.any { it is PvrSpoolReserveException } -> "PVR cache reserve reached (256 MiB)"
            causes.any { it is SmbOffsetMismatch } -> "SMB offset mismatch"
            else -> codes.joinToString(", ")
        }
        val types = causes.map { it.javaClass.simpleName }.distinct().joinToString(" -> ")
        return "$types: ${detail.ifEmpty { "storage I/O failure" }}"
    }

    fun failure(e: Throwable) = event("phase=storage_failure ${describe(e)}")
}
