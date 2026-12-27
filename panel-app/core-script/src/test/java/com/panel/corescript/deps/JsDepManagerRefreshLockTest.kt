package com.panel.corescript.deps

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.GZIPOutputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class JsDepManagerRefreshLockTest {
    @Test
    fun refreshLockWritesMetadataFromTheInstallResolutionOnly() = runBlocking {
        val server = MockWebServer()
        val root = File(System.getProperty("java.io.tmpdir"), "js-refresh-test-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val tarball = tarGz("package/package.json", """{"name":"demo-pkg","version":"1.0.0"}""")
            server.enqueue(MockResponse().setBody(registryJson("1.0.0", server.url("/v1.tgz").toString(), tarball)))
            server.enqueue(
                MockResponse()
                    .setBody(okio.Buffer().write(tarball))
                    .setHeader("Content-Type", "application/octet-stream")
            )
            val manager = JsDepManager(root, { server.url("/").toString().trimEnd('/') },
                OkHttpClient.Builder().build())

            manager.install("demo-pkg", refreshLock = true).getOrThrow()

            val lock = JSONObject(File(root, "_lock.json").readText())
                .getJSONObject("packages").getJSONObject("demo-pkg")
            assertEquals("1.0.0", lock.getString("version"))
            assertTrue(lock.getString("dirName").startsWith("demo-pkg@1.0.0"))
            assertTrue(lock.getString("tarball").endsWith("/v1.tgz"))
            // 锁文件元数据必须复用安装时解析结果，不能再查询一次 registry
            assertEquals(2, server.requestCount) // root lookup + tarball
        } finally {
            server.shutdown()
            root.deleteRecursively()
        }
    }

    private fun registryJson(version: String, tarball: String, bytes: ByteArray): String = JSONObject()
        .put("dist-tags", JSONObject().put("latest", version))
        .put("versions", JSONObject().put(version,
            JSONObject().put("dist", JSONObject().put("tarball", tarball).put("shasum", sha1(bytes)))
                .put("dependencies", JSONObject())))
        .toString()

    private fun sha1(bytes: ByteArray): String = MessageDigest.getInstance("SHA-1")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun tarGz(path: String, content: String): ByteArray {
        val header = ByteArray(512)
        fun put(offset: Int, length: Int, value: String) {
            val bytes = value.toByteArray(Charsets.US_ASCII)
            bytes.copyInto(header, offset, 0, minOf(length, bytes.size))
        }
        put(0, 100, path)
        put(100, 8, "0000644\u0000")
        put(108, 8, "0000000\u0000")
        put(116, 8, "0000000\u0000")
        val data = content.toByteArray(Charsets.UTF_8)
        put(124, 12, data.size.toString(8).padStart(11, '0') + "\u0000")
        put(136, 12, "00000000000\u0000")
        put(148, 8, "        ")
        header[156] = '0'.code.toByte()
        put(257, 6, "ustar\u0000")
        put(263, 2, "00")
        val checksum = header.sumOf { it.toInt() and 0xff }
        put(148, 8, checksum.toString(8).padStart(6, '0') + "\u0000 ")
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { gzip ->
            gzip.write(header)
            gzip.write(data)
            if (data.size % 512 != 0) gzip.write(ByteArray(512 - data.size % 512))
            gzip.write(ByteArray(1024))
        }
        return output.toByteArray()
    }
}
