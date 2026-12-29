package net.kigawa.admin.server.mcp.tools

import kotlinx.serialization.json.Json
import net.kigawa.admin.server.OrganizationDomainDto
import net.kigawa.admin.server.OrganizationDto
import net.kigawa.admin.server.OrganizationListDto
import net.kigawa.admin.server.mcp.ToolContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [#225] `organizations.mine` は REST `GET /api/organizations/mine` と同じ
 * `listMyOrganizations()` に接続している。
 *
 * - 自分が所属する組織のみを構造化 JSON で返し、他ユーザー情報や秘密値を含まない。
 * - 取得できない場合は `operation_unavailable` で fail-closed する。
 */
class ViewerOrganizationsMineTest {
    private val decodeJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun sampleOrganizations() = OrganizationListDto(
        organizations = listOf(
            OrganizationDto(
                id = "org-1",
                name = "kigawa-net",
                alias = "kigawa-net",
                enabled = true,
                description = "home lab",
                domains = listOf(OrganizationDomainDto(name = "kigawa.net", verified = true))
            ),
            OrganizationDto(id = "org-2", name = "guests")
        )
    )

    @Test
    fun `format preserves member organizations`() {
        val text = formatOrganizationList(sampleOrganizations())
        val decoded = decodeJson.decodeFromString(OrganizationListDto.serializer(), text)
        assertEquals(2, decoded.organizations.size)
        val byId = decoded.organizations.associateBy { it.id }
        assertEquals("kigawa-net", byId.getValue("org-1").name)
        assertEquals("kigawa.net", byId.getValue("org-1").domains.single().name)
        assertTrue(byId.getValue("org-1").domains.single().verified)
        assertEquals("guests", byId.getValue("org-2").name)
    }

    @Test
    fun `unavailable message never fabricates membership`() {
        val result = viewerDataUnavailable("organizations.mine")
        assertTrue(result.isError)
        val message = (result.content.single() as ToolContent.Text).text
        assertTrue(message.startsWith("operation_unavailable:"))
        assertTrue(message.contains("organizations.mine"))
        assertFalse(message.contains("healthy", ignoreCase = true))
    }
}
