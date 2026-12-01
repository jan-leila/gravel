package com.anopticlabs.gravel.pkjs

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class DataUrlDownloadTest {
    private fun success(url: String, contentDisposition: String? = null, maxBytes: Int = MAX_DATA_URL_DOWNLOAD_BYTES) =
        assertIs<DataUrlParseResult.Success>(parseDataUrlDownload(url, contentDisposition, maxBytes)).download

    @Test
    fun base64WithNameParameter() {
        val d = success(
            "data:application/vnd.openxmlformats-officedocument.spreadsheetml.sheet;name=ro-diary.xlsx;base64,UEsDBA=="
        )
        assertEquals("ro-diary.xlsx", d.fileName)
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", d.mimeType)
        assertContentEquals(byteArrayOf(0x50, 0x4B, 0x03, 0x04), d.bytes)
    }

    @Test
    fun filenameParameterAndPercentEncodedName() {
        val d = success("data:text/csv;filename=my%20diary.csv;base64,YSxi")
        assertEquals("my diary.csv", d.fileName)
        assertEquals("a,b", d.bytes.decodeToString())
    }

    @Test
    fun base64ToleratesMissingPaddingWhitespaceAndEscapes() {
        assertEquals("hello", success("data:text/plain;base64,aGVs bG8").bytes.decodeToString())
        assertEquals("hi", success("data:text/plain;base64,aGk%3D").bytes.decodeToString())
        assertEquals("hi", success("data:text/plain;BASE64,aGk").bytes.decodeToString())
    }

    @Test
    fun percentEncodedBody() {
        val d = success("data:text/csv;charset=utf-8,date%2Cmood%0A2026-11-30%2C%C3%A9t%C3%A9")
        assertEquals("date,mood\n2026-11-30,été", d.bytes.decodeToString())
        assertEquals("text/csv", d.mimeType)
        assertNull(d.fileName)
    }

    @Test
    fun unescapedNonAsciiIsUtf8() {
        assertEquals("ü😀", success("data:text/plain,ü😀").bytes.decodeToString())
    }

    @Test
    fun emptyMediaTypeDefaultsToTextPlain() {
        assertEquals("text/plain", success("data:,abc").mimeType)
        assertEquals("text/plain", success("data:;base64,YWJj").mimeType)
    }

    @Test
    fun invalidMediaTypeBecomesOctetStream() {
        assertEquals("application/octet-stream", success("data:not a type,x").mimeType)
    }

    @Test
    fun mediaTypeIsLowercased() {
        assertEquals("text/csv", success("data:Text/CSV,x").mimeType)
    }

    @Test
    fun contentDispositionIsTheFallbackName() {
        assertEquals("a.txt", success("data:text/plain,x", "attachment; filename=\"a.txt\"").fileName)
        assertEquals("b.txt", success("data:text/plain;name=b.txt,x", "attachment; filename=a.txt").fileName)
    }

    @Test
    fun otherSchemesAreNotDataUrls() {
        assertEquals(DataUrlParseResult.NotDataUrl, parseDataUrlDownload("blob:null/1234"))
        assertEquals(DataUrlParseResult.NotDataUrl, parseDataUrlDownload("https://example.com/a.csv"))
    }

    @Test
    fun malformedInput() {
        assertEquals(DataUrlParseResult.Malformed, parseDataUrlDownload("data:text/plain;base64"))
        assertEquals(DataUrlParseResult.Malformed, parseDataUrlDownload("data:text/plain;base64,@@@@"))
        assertEquals(DataUrlParseResult.Malformed, parseDataUrlDownload("data:text/plain,50%"))
        assertEquals(DataUrlParseResult.Malformed, parseDataUrlDownload("data:text/plain,%zz"))
    }

    @Test
    fun sizeCap() {
        assertEquals(4, success("data:;base64,AAAAAA==", maxBytes = 4).bytes.size)
        assertEquals(DataUrlParseResult.TooLarge, parseDataUrlDownload("data:;base64,AAAAAAA=", maxBytes = 4))
        assertEquals(DataUrlParseResult.TooLarge, parseDataUrlDownload("data:,12345", maxBytes = 4))
        // Rejected on encoded length alone, before decoding.
        assertEquals(DataUrlParseResult.TooLarge, parseDataUrlDownload("data:;base64," + "A".repeat(100), maxBytes = 4))
    }

    @Test
    fun fileNamesAreSanitised() {
        assertEquals("passwd", success("data:text/plain;name=..%2F..%2Fetc%2Fpasswd,x").fileName)
        assertEquals("evil.txt", sanitiseFileName("C:\\Users\\evil.txt"))
        assertEquals("ab.txt", sanitiseFileName("a\u0000b\n.txt"))
        assertNull(sanitiseFileName(".."))
        assertNull(sanitiseFileName("dir/"))
        assertNull(sanitiseFileName("   "))
        assertNull(sanitiseFileName(null))
        val long = sanitiseFileName("x".repeat(300) + ".xlsx")!!
        assertEquals(120, long.length)
        assertEquals(true, long.endsWith(".xlsx"))
    }
}
