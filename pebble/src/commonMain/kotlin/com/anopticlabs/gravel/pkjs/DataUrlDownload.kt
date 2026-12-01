package com.anopticlabs.gravel.pkjs

import kotlin.io.encoding.Base64

/** A file a watchapp settings page asked to download, decoded from a `data:` URL. */
class DataUrlDownload(
    /** Sanitised name the page suggested, or null when it suggested none. */
    val fileName: String?,
    val mimeType: String,
    val bytes: ByteArray,
)

sealed interface DataUrlParseResult {
    class Success(val download: DataUrlDownload) : DataUrlParseResult
    data object NotDataUrl : DataUrlParseResult
    data object Malformed : DataUrlParseResult
    data object TooLarge : DataUrlParseResult
}

/** The decoded file is held in memory twice over (bytes and the URL string) until written. */
const val MAX_DATA_URL_DOWNLOAD_BYTES = 4 * 1024 * 1024

private const val MAX_FILE_NAME_LENGTH = 120
private const val DEFAULT_MIME_TYPE = "application/octet-stream"
private val MIME_TYPE = Regex("^[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+$")
private val base64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

/**
 * Parses `data:[<mediatype>][;base64],<data>` (RFC 2397, decoded the way the WHATWG fetch
 * spec does: the body is percent-decoded first, then base64-decoded ignoring whitespace).
 *
 * The file name comes from a `name=` or `filename=` parameter of the media type, else from
 * [contentDisposition]'s `filename=`; Android WebView's DownloadListener does not receive an
 * `<a download="…">` value, and a data: URL has no Content-Disposition of its own.
 */
fun parseDataUrlDownload(
    url: String,
    contentDisposition: String? = null,
    maxBytes: Int = MAX_DATA_URL_DOWNLOAD_BYTES,
): DataUrlParseResult {
    if (!url.startsWith("data:", ignoreCase = true)) return DataUrlParseResult.NotDataUrl
    val comma = url.indexOf(',')
    if (comma < 0) return DataUrlParseResult.Malformed
    val header = url.substring(5, comma).split(';').map { it.trim() }
    val isBase64 = header.size > 1 && header.last().equals("base64", ignoreCase = true)
    val params = if (isBase64) header.drop(1).dropLast(1) else header.drop(1)

    val bodyLength = url.length - comma - 1
    // A generous bound on the encoded length (whitespace, escapes), so an oversized body is
    // rejected before it is decoded; the exact check is on the decoded size below.
    val maxEncodedLength = maxBytes.toLong() * if (isBase64) 2 else 3
    if (bodyLength > maxEncodedLength) return DataUrlParseResult.TooLarge

    val percentDecoded = percentDecode(url, comma + 1) ?: return DataUrlParseResult.Malformed
    val bytes = if (isBase64) {
        val compact = percentDecoded.decodeToString().filterNot { it in " \t\n\r\u000C" }
        runCatching { base64.decode(compact) }.getOrNull() ?: return DataUrlParseResult.Malformed
    } else {
        percentDecoded
    }
    if (bytes.size > maxBytes) return DataUrlParseResult.TooLarge

    val mimeType = header.first().lowercase().takeIf { MIME_TYPE.matches(it) }
        ?: if (header.first().isEmpty()) "text/plain" else DEFAULT_MIME_TYPE
    val nameParam = params.firstNotNullOfOrNull { param ->
        val key = param.substringBefore('=', "").trim().lowercase()
        if (key == "name" || key == "filename") param.substringAfter('=') else null
    }?.let { percentDecode(it, 0)?.decodeToString() }
    val fileName = sanitiseFileName(nameParam ?: contentDispositionFileName(contentDisposition))
    return DataUrlParseResult.Success(DataUrlDownload(fileName, mimeType, bytes))
}

/** Last path segment only, no control characters, not `.`/`..`, at most 120 characters. */
fun sanitiseFileName(name: String?): String? {
    if (name == null) return null
    val cleaned = name.trim().trim('"')
        .substringAfterLast('/').substringAfterLast('\\')
        .filterNot { it.isISOControl() }
        .trim()
    if (cleaned.isEmpty() || cleaned.all { it == '.' }) return null
    if (cleaned.length <= MAX_FILE_NAME_LENGTH) return cleaned
    // Keep the extension when shortening.
    val ext = cleaned.substringAfterLast('.', "").take(16)
    val keep = MAX_FILE_NAME_LENGTH - if (ext.isEmpty()) 0 else ext.length + 1
    return cleaned.take(keep) + if (ext.isEmpty()) "" else ".$ext"
}

private fun contentDispositionFileName(contentDisposition: String?): String? =
    contentDisposition?.split(';')?.firstNotNullOfOrNull { part ->
        val key = part.substringBefore('=', "").trim().lowercase()
        if (key == "filename") part.substringAfter('=').trim().trim('"') else null
    }

/** RFC 3986 percent-decoding of [s] from [start] to bytes; null on a broken escape. */
private fun percentDecode(s: String, start: Int): ByteArray? {
    if (s.indexOf('%', start) < 0) return s.substring(start).encodeToByteArray()
    val out = ByteArrayBuilder(s.length - start)
    var i = start
    while (i < s.length) {
        val c = s[i]
        if (c == '%') {
            if (i + 2 >= s.length) return null
            val hi = s[i + 1].digitToIntOrNull(16) ?: return null
            val lo = s[i + 2].digitToIntOrNull(16) ?: return null
            out.add(((hi shl 4) or lo).toByte())
            i += 3
        } else {
            // Run of unescaped characters, UTF-8 encoded as a whole so surrogate pairs survive.
            val end = s.indexOf('%', i).let { if (it < 0) s.length else it }
            out.addAll(s.substring(i, end).encodeToByteArray())
            i = end
        }
    }
    return out.toByteArray()
}

private class ByteArrayBuilder(capacity: Int) {
    private var buf = ByteArray(maxOf(capacity, 16))
    private var size = 0
    fun add(b: Byte) {
        ensure(1)
        buf[size++] = b
    }
    fun addAll(bytes: ByteArray) {
        ensure(bytes.size)
        bytes.copyInto(buf, size)
        size += bytes.size
    }
    private fun ensure(extra: Int) {
        if (size + extra > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + extra))
    }
    fun toByteArray(): ByteArray = buf.copyOf(size)
}
