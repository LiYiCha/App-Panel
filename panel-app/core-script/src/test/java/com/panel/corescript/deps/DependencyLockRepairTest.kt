package com.panel.corescript.deps

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class DependencyLockRepairTest {
    @Test
    fun repairRemovesMalformedAndMissingJsEntriesButKeepsInstalledLock() {
        val root = File(System.getProperty("java.io.tmpdir"), "js-deps-test-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val installed = File(root, "dayjs@1.2.3").apply { mkdirs() }
            File(root, "_lock.json").writeText(
                JSONObject().put("packages", JSONObject()
                    .put("dayjs", JSONObject().put("version", "1.2.3").put("dirName", installed.name))
                    .put("missing", JSONObject().put("version", "2.0.0").put("dirName", "missing@2.0.0"))
                    .put("bad", JSONObject().put("version", "1").put("dirName", "../outside")))
                    .toString()
            )

            JsDepManager(root).repairLock().getOrThrow()

            val packages = JSONObject(File(root, "_lock.json").readText()).getJSONObject("packages")
            assertTrue(packages.has("dayjs"))
            assertFalse(packages.has("missing"))
            assertFalse(packages.has("bad"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun malformedPyLockIsRemovedAndUninstallPrunesEntries() = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "py-deps-test-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            File(root, "_lock.json").writeText("not-json")
            val manager = PyDepManager(root)
            manager.repairLock().getOrThrow()
            assertFalse(File(root, "_lock.json").exists())

            val installed = File(root, "demo-1.0-py3-none-any").apply { mkdirs() }
            File(root, "_lock.json").writeText(JSONObject().put("packages", JSONObject()
                .put("demo", JSONObject().put("version", "1.0").put("filename", "${installed.name}.whl"))
            ).toString())
            manager.uninstall(installed.name).getOrThrow()
            val packages = JSONObject(File(root, "_lock.json").readText()).getJSONObject("packages")
            assertEquals(0, packages.length())
        } finally {
            root.deleteRecursively()
        }
    }
}
