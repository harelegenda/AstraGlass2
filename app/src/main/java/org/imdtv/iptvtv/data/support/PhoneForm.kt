package org.imdtv.iptvtv.data.support

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.io.InputStream
import java.io.PushbackInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.imdtv.iptvtv.data.source.LocalPlaylistStore

data class PhonePlaylistUpload(
    val fileLabel: String, val choiceLabel: String, val invalidText: String,
    val importFile: (InputStream, String) -> String,
    val discardFile: (String) -> Unit,
)

/** One phone form field: [key] is sent back, [secret] fields are never filled in (blank = keep what the TV has). */
data class PhoneField(val key: String, val label: String, val value: String = "", val secret: Boolean = false, val types: Set<String> = emptySet())

/**
 * Add / edit playlist from a phone: serves a form at /[path] on the local network (a short address people can type) and
 * hands the first submitted form to [onSubmit] (then stops). No secret is ever in the page, and the caller decides whether a received form fills TV fields or is saved immediately. [types] non-empty = a type picker; each field shows only for its [PhoneField.types].
 */
class PhoneFormServer(
    addr: InetAddress, private val path: String, private val title: String, private val types: List<String>, private val type: String,
    private val fields: List<PhoneField>, private val sendLabel: String, private val doneText: String,
    private val upload: PhonePlaylistUpload? = null,
    private val onSubmit: (Map<String, String>) -> Unit,
) {
    private val sessionToken = UUID.randomUUID().toString()
    private val expiresAt = System.currentTimeMillis() + 10 * 60_000L
    // Port 80 needs root on Android: a fixed 8080 keeps the address short, any free port if it's taken.
    private val socket = ServerSocket().apply {
        reuseAddress = true // the next link binds 8080 again straight after a send
        runCatching { bind(java.net.InetSocketAddress(addr, PORT), 4) }.getOrElse { bind(java.net.InetSocketAddress(addr, 0), 4) }
    }
    /** What to type: no scheme, so it's short. */
    val address = "${addr.hostAddress}:${socket.localPort}/$path"
    val url = "http://$address"

    init {
        socket.soTimeout = 1000
        Thread({ loop() }, "phone-form").apply { isDaemon = true }.start()
    }

    fun stop() = runCatching { socket.close() }

    private fun loop() {
        while (!socket.isClosed) {
            if (System.currentTimeMillis() >= expiresAt) { stop(); break }
            try { socket.accept().use { handle(it) } } catch (e: IOException) { /* closed, or a client went away */ }
        }
    }

    private fun handle(c: Socket) {
        c.soTimeout = 10_000
        val inp = c.getInputStream().buffered()
        val head = StringBuilder()
        while (head.length < 8192 && !head.endsWith("\r\n\r\n")) { val b = inp.read(); if (b < 0) break; head.append(b.toChar()) }
        val out = c.getOutputStream()
        fun reply(status: String, html: String) {
            val body = html.toByteArray()
            out.write(("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray()); out.write(body); out.flush()
        }
        if (System.currentTimeMillis() >= expiresAt) return reply("410 Gone", "")
        if (!head.endsWith("\r\n\r\n")) return reply("400 Bad Request", "")
        when (phoneRequest(head.lineSequence().first(), path)) {
            "GET" -> reply("200 OK", page())
            "POST" -> {
                if (upload != null) {
                    var imported: String? = null
                    var accepted = false
                    try {
                        val headers = head.lineSequence().drop(1).filter { ':' in it }.map {
                            it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
                        }.toList()
                        require(headers.none { it.first == "transfer-encoding" })
                        val lengths = headers.filter { it.first == "content-length" }
                        require(lengths.size == 1)
                        val length = lengths.single().second.toLong()
                        require(length in 1..(LocalPlaylistStore.MAX_BYTES + 65536))
                        val contentType = headers.single { it.first == "content-type" }.second
                        require(contentType.substringBefore(';').trim().equals("multipart/form-data", true))
                        val boundary = Regex("(?:^|;)\\s*boundary=(?:\"([^\"]+)\"|([^;\\s]+))", RegexOption.IGNORE_CASE)
                            .find(contentType)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: error("boundary")
                        require(boundary.length in 1..200 && boundary.all { it.code in 32..126 })
                        val limited = object : InputStream() {
                            var left = length
                            override fun read(): Int {
                                if (left == 0L) return -1
                                val b = inp.read()
                                require(b >= 0)
                                left--
                                return b
                            }
                        }
                        val stream = PushbackInputStream(limited, boundary.length + 8)
                        require(multipartLine(stream) == "--$boundary")
                        val form = linkedMapOf<String, String>()
                        var fileSeen = false
                        var textBytes = 0
                        var partCount = 0
                        while (true) {
                            require(++partCount <= 32)
                            var headerBytes = 0
                            var disposition: String? = null
                            while (true) {
                                val line = multipartLine(stream)
                                headerBytes += line.length + 2
                                require(headerBytes <= 8192)
                                if (line.isEmpty()) break
                                if (line.substringBefore(':').equals("Content-Disposition", true)) {
                                    require(disposition == null)
                                    disposition = line.substringAfter(':').trim()
                                }
                            }
                            val d = requireNotNull(disposition)
                            require(d.substringBefore(';').equals("form-data", true))
                            fun parameter(key: String) = Regex("(?:^|;)\\s*$key=\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)
                            val key = requireNotNull(parameter("name"))
                            val filename = parameter("filename")
                            val part = MultipartPart(stream, "\r\n--$boundary".toByteArray(Charsets.US_ASCII))
                            if (filename != null) {
                                require(key == "playlist" && !fileSeen)
                                fileSeen = true
                                if (filename.isNotEmpty()) {
                                    require(form["session"] == sessionToken && System.currentTimeMillis() < expiresAt)
                                    require(form["type"] == "M3U")
                                    imported = upload.importFile(part, filename)
                                } else require(part.read() == -1)
                            } else {
                                require(key != "playlist" && key !in form)
                                val bytes = ByteArrayOutputStream()
                                while (true) {
                                    val b = part.read()
                                    if (b < 0) break
                                    require(++textBytes <= MAX_BODY)
                                    bytes.write(b)
                                }
                                form[key] = bytes.toString("UTF-8")
                            }
                            // Every part must end at a boundary, never just at the declared body length.
                            require(part.finished)
                            val tail = multipartLine(stream)
                            if (tail == "--") break
                            require(tail.isEmpty())
                        }
                        require(form.remove("session") == sessionToken && System.currentTimeMillis() < expiresAt)
                        val selected = form["type"] ?: type
                        require(selected == type || selected in types)
                        if (selected == "M3U") {
                            val address = form["murl"].orEmpty().trim()
                            require(imported == null || address.isEmpty())
                            require(address.isEmpty() || address.toHttpUrlOrNull() != null)
                            require(imported != null || address.isNotEmpty() || fields.any { it.key == "murl" && it.secret && it.value.isNotEmpty() })
                            imported?.let { form["murl"] = it }
                        } else require(imported == null)
                        require(!socket.isClosed && System.currentTimeMillis() < expiresAt)
                        onSubmit(form)
                        accepted = true
                        reply("200 OK", shell("<p>${esc(doneText)}</p>"))
                        stop()
                    } catch (_: Exception) {
                        if (!accepted) reply("400 Bad Request", page(upload.invalidText))
                    } finally {
                        if (!accepted) imported?.let { upload.discardFile(it) }
                    }
                    return
                }
                val len = Regex("(?im)^content-length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..MAX_BODY }
                    ?: return reply("413 Payload Too Large", "")
                val body = ByteArray(len)
                var received = 0
                while (received < len) {
                    val count = inp.read(body, received, len - received)
                    if (count < 0) return reply("400 Bad Request", "")
                    received += count
                }
                val form = try { parseForm(String(body, Charsets.UTF_8)) } catch (_: IllegalArgumentException) { return reply("400 Bad Request", "") }
                if (socket.isClosed || System.currentTimeMillis() >= expiresAt || form["session"] != sessionToken)
                    return reply("403 Forbidden", "")
                onSubmit(form - "session")
                reply("200 OK", shell("<p>${esc(doneText)}</p>"))
                stop() // one form per QR code
            }
            else -> reply("404 Not Found", "")
        }
    }

    private fun page(error: String? = null): String {
        val picker = if (types.isEmpty()) "<input type=hidden name=type value=\"${esc(type)}\">"
            else "<select name=type id=t>" + types.joinToString("") { "<option${if (it == type) " selected" else ""}>${esc(it)}</option>" } + "</select>"
        // Secrets are never filled in; passwords are masked, a (blank) address isn't: typed blind, a long URL goes wrong.
        val rows = fields.joinToString("") { f ->
            "<label data-t=\"${f.types.joinToString(" ")}\">${esc(f.label)}<input name=\"${esc(f.key)}\" value=\"${esc(if (f.secret) "" else f.value)}\"" +
                "${if (f.secret && !f.key.endsWith("url")) " type=password" else ""} autocapitalize=off autocorrect=off spellcheck=false></label>"
        }
        // Shows only the fields of the picked type.
        val js = "<script>var t=document.getElementById('t');function s(){var v=t?t.value:'${esc(type)}';" +
            "document.querySelectorAll('label').forEach(function(l){var d=l.dataset.t;l.style.display=!d||d.split(' ').indexOf(v)>=0?'':'none'})}" +
            "if(t)t.onchange=s;s()</script>"
        val file = upload?.let {
            "<label data-t=\"M3U\">${esc(it.fileLabel)}<input type=\"file\" name=\"playlist\" accept=\".m3u,.m3u8,audio/x-mpegurl,application/vnd.apple.mpegurl\"></label>" +
                "<label data-t=\"M3U\">${esc(it.choiceLabel)}</label>"
        }.orEmpty()
        val session = "<input type=hidden name=session value=\"${esc(sessionToken)}\">"
        val encoding = if (upload == null) "" else " enctype=\"multipart/form-data\""
        return shell((error?.let { "<p>${esc(it)}</p>" } ?: "") + "<form method=post$encoding>$session$picker$rows$file<button>${esc(sendLabel)}</button></form>$js")
    }

    private fun shell(content: String) = "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">" +
        "<title>${esc(title)}</title><style>body{font:16px system-ui,sans-serif;margin:0;padding:16px;background:#0b1530;color:#fff}" +
        "h1{font-size:20px}label{display:block;margin:12px 0;font-size:14px;color:#c8d0e0}input,select{display:block;width:100%;box-sizing:border-box;" +
        "margin-top:4px;padding:12px;font-size:16px;border-radius:8px;border:1px solid #3a4a70;background:#14204a;color:#fff}" +
        "button{width:100%;margin-top:16px;padding:14px;font-size:17px;border:0;border-radius:8px;background:#e5a00d;color:#000;font-weight:600}</style>" +
        "<h1>${esc(title)}</h1>$content"

    private companion object { const val MAX_BODY = 16 * 1024; const val PORT = 8080 }
}

/** "GET" or "POST" for exactly `/<path>` (a trailing slash is fine; no query string), else null. */
fun phoneRequest(requestLine: String, path: String): String? {
    val p = requestLine.trimEnd().split(' ')
    if (p.size != 3 || !p[2].startsWith("HTTP/1.") || p[0] !in setOf("GET", "POST")) return null
    return p[0].takeIf { p[1].trimEnd('/').equals("/$path", ignoreCase = true) }
}

/** An application/x-www-form-urlencoded body; later duplicates win. */
fun parseForm(body: String): Map<String, String> = body.split('&').filter { '=' in it }.associate {
    val (k, v) = it.split('=', limit = 2)
    URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
}

/** Bounded ASCII protocol lines; playlist bytes never pass through a String. */
private fun multipartLine(input: InputStream): String {
    val bytes = ByteArrayOutputStream()
    while (bytes.size() <= 8192) {
        val b = input.read()
        require(b >= 0)
        if (b == 13) {
            require(input.read() == 10)
            return bytes.toString("UTF-8")
        }
        require(b != 10)
        bytes.write(b)
    }
    error("Multipart header too large")
}

/** Exposes one part as a stream and consumes only its boundary, leaving the suffix to the caller. */
private class MultipartPart(private val source: PushbackInputStream, private val boundary: ByteArray) : InputStream() {
    var finished = false
        private set
    private val lookahead = ByteArray(boundary.size - 1)

    override fun read(): Int {
        if (finished) return -1
        val first = source.read()
        require(first >= 0)
        if (first != boundary[0].toInt()) return first
        var count = 0
        while (count < lookahead.size) {
            val b = source.read()
            if (b < 0) break
            lookahead[count++] = b.toByte()
        }
        if (count == lookahead.size && lookahead.indices.all { lookahead[it] == boundary[it + 1] }) {
            finished = true
            return -1
        }
        source.unread(lookahead, 0, count)
        return first
    }

    override fun close() = Unit // The HTTP request owns the underlying stream.
}

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
