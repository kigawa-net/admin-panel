package net.kigawa.admin.server.mcp.tools

import net.kigawa.admin.server.ActionResultDto
import net.kigawa.admin.server.KeycloakUserDto
import net.kigawa.admin.server.KeycloakUserListDto
import net.kigawa.admin.server.mcp.CallToolResult
import net.kigawa.admin.server.mcp.ToolContent
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdminToolsFailClosedTest {
    private fun text(result: CallToolResult): String =
        (result.content.single() as ToolContent.Text).text

    @Test
    fun `unimplemented administrative tools reject success`() {
        val names = listOf(
            "github_app.ci_token.get",
            "github_app.ci_token.set",
            "github_app.ci_token.delete",
        )
        for (name in names) {
            val result = unavailableAdminMcpTool(name)
            assertTrue(result.isError, "Stub $name must not claim successful execution")
            val text = text(result)
            assertTrue(text.startsWith("operation_unavailable:"))
            assertTrue(text.contains(name))
            assertFalse(text.contains("password=", ignoreCase = true))
            assertFalse(text.contains("token=", ignoreCase = true))
        }
    }

    @Test
    fun `failed action result is reported as error`() {
        val result = adminActionResult(ActionResultDto(false, "Keycloak管理APIのサービスアカウントが未設定です"))
        assertTrue(result.isError)
        assertTrue(text(result).contains("\"success\":false"))
    }

    @Test
    fun `successful action result is reported as success`() {
        val result = adminActionResult(ActionResultDto(true, "ユーザーを作成しました"))
        assertFalse(result.isError)
        assertTrue(text(result).contains("\"success\":true"))
    }

    @Test
    fun `unavailable user list fails closed and list is serialized`() {
        val unavailable = adminUserListResult(null)
        assertTrue(unavailable.isError)
        assertTrue(text(unavailable).startsWith("operation_unavailable:"))

        val ok = adminUserListResult(KeycloakUserListDto(listOf(
            KeycloakUserDto(id = "u1", username = "alice", email = "a@example.com", enabled = true)
        )))
        assertFalse(ok.isError)
        assertTrue(text(ok).contains("\"username\":\"alice\""))
    }

    @Test
    fun `unavailable organization list fails closed and list is serialized`() {
        val unavailable = adminOrganizationListResult(null)
        assertTrue(unavailable.isError)
        assertTrue(text(unavailable).startsWith("operation_unavailable:"))

        val ok = adminOrganizationListResult(net.kigawa.admin.server.OrganizationListDto(emptyList()))
        assertFalse(ok.isError)
        assertTrue(text(ok).contains("\"organizations\":[]"))
    }

    @Test
    fun `user lookup errors are fail closed`() {
        assertNull(lookupErrorResult("users.delete", KeycloakUserLookup.Found("u1")))
        val notFound = assertNotNull(lookupErrorResult("users.delete", KeycloakUserLookup.NotFound))
        assertTrue(notFound.isError)
        assertTrue(text(notFound).startsWith("user_not_found:"))
        val unavailable = assertNotNull(lookupErrorResult("users.delete", KeycloakUserLookup.Unavailable))
        assertTrue(unavailable.isError)
        assertTrue(text(unavailable).startsWith("operation_unavailable:"))
        assertFalse(text(notFound).contains("password", ignoreCase = true))
    }
}
