package org.imdtv.iptvtv.recording
import java.io.File
internal object PvrDiagnostics {
 private var file: File? = null
 @Synchronized fun init(dir: File) { file = File(dir, "pvr_diagnostics.log") }
 @Synchronized fun event(message: String) { runCatching {
  val f = file ?: return
  if (f.length() > 128 * 1024) { val old = File(f.parentFile, "pvr_diagnostics.log.1"); old.delete(); f.renameTo(old) }
  f.appendText("${System.currentTimeMillis()} ${message.take(512)}\n")
 } }
 fun failure(e: Throwable) { val code = generateSequence(e) { it.cause }.take(16).filterIsInstance<com.hierynomus.mssmb2.SMBApiException>().firstOrNull()?.statusCode
 event("phase=smb_write type=${e.javaClass.simpleName} status=${code?.toString(16)}") }
}
