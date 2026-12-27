package com.panel.app.data.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class TextFileImporterTest {

    private val extensions = TextFileImporter.REMOTE_SCRIPT_EXTENSIONS

    @Test
    fun `sanitize keeps supported extension and lowercases it`() {
        assertEquals("hello.js", TextFileImporter.sanitizeFileName("dir/hello.JS", extensions))
    }

    @Test
    fun `sanitize replaces illegal characters`() {
        assertEquals("a_b.py", TextFileImporter.sanitizeFileName("a:b.py", extensions))
    }

    @Test
    fun `sanitize rejects unsupported extension`() {
        assertNull(TextFileImporter.sanitizeFileName("package.zip", extensions))
    }

    @Test
    fun `sanitize rejects file without extension`() {
        assertNull(TextFileImporter.sanitizeFileName("script", extensions))
    }

    @Test
    fun `sanitize handles path traversal and empty stem`() {
        assertEquals("imported.js", TextFileImporter.sanitizeFileName("../../.js", extensions))
    }

    @Test
    fun `decode plain utf8`() {
        val (text, encoding) = TextFileImporter.decodeText("你好".toByteArray(StandardCharsets.UTF_8))
        assertEquals("你好", text)
        assertEquals("UTF-8", encoding)
    }

    @Test
    fun `decode utf8 with bom`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val bytes = bom + "你好".toByteArray(StandardCharsets.UTF_8)
        val (text, encoding) = TextFileImporter.decodeText(bytes)
        assertEquals("你好", text)
        assertEquals("UTF-8 BOM", encoding)
    }

    @Test
    fun `decode utf16 little endian with bom`() {
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val bytes = bom + "你好".toByteArray(StandardCharsets.UTF_16LE)
        val (text, encoding) = TextFileImporter.decodeText(bytes)
        assertEquals("你好", text)
        assertEquals("UTF-16LE", encoding)
    }

    @Test
    fun `decode gb18030 when utf8 fails`() {
        val gb = Charset.forName("GB18030")
        val (text, encoding) = TextFileImporter.decodeText("中文".toByteArray(gb))
        assertEquals("中文", text)
        assertEquals("GB18030", encoding)
    }

    @Test
    fun `fallback to latin1 for non utf8 non gb bytes`() {
        val (text, encoding) = TextFileImporter.decodeText(byteArrayOf(0xE9.toByte()))
        assertEquals("é", text)
        assertEquals("ISO-8859-1", encoding)
    }
}
