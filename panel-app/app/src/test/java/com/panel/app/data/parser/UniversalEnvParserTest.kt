package com.panel.app.data.parser

import com.google.gson.JsonParser
import com.panel.app.data.model.UnifiedEnv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalEnvParserTest {

    private val trickyValue = "line1\nline2 \"quoted\" C:\\path\\file & more"

    @Test
    fun `export produces valid json with escapes`() {
        val json = UniversalEnvParser.exportJson(
            listOf(
                UnifiedEnv(
                    id = "1",
                    name = "COOKIE",
                    value = trickyValue,
                    remarks = "备注",
                    enabled = false
                )
            )
        )
        // 必须能被标准 JSON 解析器解析（换行/引号/反斜杠均已正确转义）
        val array = JsonParser.parseString(json).asJsonArray
        val obj = array[0].asJsonObject
        assertEquals("COOKIE", obj["name"].asString)
        assertEquals(trickyValue, obj["value"].asString)
        assertEquals("备注", obj["remarks"].asString)
        assertFalse(obj["enabled"].asBoolean)
    }

    @Test
    fun `export then import keeps value byte for byte`() {
        val original = UnifiedEnv(id = "1", name = "COOKIE", value = trickyValue, remarks = "备注")
        val json = UniversalEnvParser.exportJson(listOf(original))

        val parsed = UniversalEnvParser.parseText(json, splitAtAccount = false)
        assertEquals(1, parsed.size)
        assertEquals(original.name, parsed[0].name)
        assertEquals(original.value, parsed[0].value)
        assertEquals(original.remarks, parsed[0].remarks)
        assertTrue(parsed[0].enabled)
    }
}
