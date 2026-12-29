package net.kigawa.admin.server.mcp.tools

import net.kigawa.admin.server.ActionResultDto
import net.kigawa.admin.server.DrainResultDto
import net.kigawa.admin.server.mcp.ToolContent
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OperatorToolsFailClosedTest {
    private fun text(result: net.kigawa.admin.server.mcp.CallToolResult): String =
        (result.content.single() as ToolContent.Text).text

    @Test
    fun `failed action result is reported as error`() {
        val result = operatorActionResult(ActionResultDto(false, "not in cluster"))
        assertTrue(result.isError, "Failed operator action must not look successful")
        val text = text(result)
        assertTrue(text.contains("\"success\":false"))
        assertTrue(text.contains("not in cluster"))
    }

    @Test
    fun `successful action result is reported as success`() {
        val result = operatorActionResult(ActionResultDto(true, "cordoned"))
        assertFalse(result.isError)
        assertTrue(text(result).contains("\"success\":true"))
    }

    @Test
    fun `drain result with failures is reported as error`() {
        val failed = operatorDrainResult(DrainResultDto(evicted = 1, skipped = 0, failed = 1, errors = listOf("x")))
        assertTrue(failed.isError)
        assertTrue(text(failed).contains("\"failed\":1"))

        val ok = operatorDrainResult(DrainResultDto(evicted = 2, skipped = 1, failed = 0, errors = emptyList()))
        assertFalse(ok.isError)
        assertTrue(text(ok).contains("\"evicted\":2"))
    }
}
