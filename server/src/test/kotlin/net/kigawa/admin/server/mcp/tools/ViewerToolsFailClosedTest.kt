package net.kigawa.admin.server.mcp.tools

import net.kigawa.admin.server.mcp.ToolContent
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ViewerToolsFailClosedTest {
    @Test
    fun `unavailable viewer response never invents healthy infrastructure`() {
        // viewer tool は実サービス接続済みだが、取得失敗時はこの fail-closed 応答に倒す。
        val toolName = "dashboard.get"
        val result = viewerDataUnavailable(toolName)
        assertTrue(result.isError, "$toolName cannot report success without a data service")
        val message = (result.content.single() as ToolContent.Text).text
        assertTrue(message.startsWith("operation_unavailable:"))
        assertTrue(message.contains(toolName))
        assertFalse(message.contains("healthy", ignoreCase = true))
        assertFalse(message.contains("uptime", ignoreCase = true))
        assertFalse(message.contains("resource utilization", ignoreCase = true))
    }
}
