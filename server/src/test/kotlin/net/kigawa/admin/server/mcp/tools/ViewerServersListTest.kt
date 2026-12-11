package net.kigawa.admin.server.mcp.tools

import kotlinx.serialization.json.Json
import net.kigawa.admin.server.PciDeviceInfo
import net.kigawa.admin.server.ServerStatusDto
import net.kigawa.admin.server.ServerStatusListDto
import net.kigawa.admin.server.mcp.ToolContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [#225] `servers.list` は REST `GET /api/servers` と同じ
 * `fetchServerStatuses()` に接続している。
 *
 * - 取得結果は構造化 JSON のまま返し、成功を偽装しない。
 * - 取得できない場合は `operation_unavailable` で fail-closed する
 *   (到達不能環境の CI でも決定的に検証できるのはこの経路)。
 */
class ViewerServersListTest {
    // formatServerStatusList は explicitNulls=false で encode するため、
    // decode 側も欠落 null フィールドを許容する。
    private val decodeJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun sampleStatuses() = ServerStatusListDto(
        servers = listOf(
            ServerStatusDto(
                id = "k8s-worker1",
                name = "k8s-worker1",
                role = "WORKER",
                ready = true,
                schedulable = true,
                kubeletVersion = "v1.33.0",
                osImage = "Ubuntu 24.04",
                cpuCapacity = "8",
                memoryCapacity = "32817188Ki",
                podCount = 42,
                podCapacity = 110,
                cpuUsageCores = 2.5,
                memoryUsageBytes = 8589934592L,
                pciDevices = listOf(
                    PciDeviceInfo(className = "Ethernet controller", vendorId = "8086", deviceId = "1521")
                )
            ),
            ServerStatusDto(
                id = "k8s-worker3",
                name = "k8s-worker3",
                role = "WORKER",
                ready = false,
                schedulable = false,
                kubeletVersion = "v1.33.0",
                osImage = "Ubuntu 24.04",
                cpuCapacity = "8",
                memoryCapacity = "32817188Ki",
                podCount = null,
                podCapacity = 110
            )
        )
    )

    @Test
    fun `format preserves all servers and their readiness`() {
        val text = formatServerStatusList(sampleStatuses())
        val decoded = decodeJson.decodeFromString(ServerStatusListDto.serializer(), text)
        assertEquals(2, decoded.servers.size)
        val byName = decoded.servers.associateBy { it.name }
        assertTrue(byName.getValue("k8s-worker1").ready)
        assertFalse(byName.getValue("k8s-worker3").ready)
        assertEquals(42, byName.getValue("k8s-worker1").podCount)
        assertEquals(2.5, byName.getValue("k8s-worker1").cpuUsageCores)
        assertEquals("8086", byName.getValue("k8s-worker1").pciDevices.single().vendorId)
    }

    @Test
    fun `unavailable message never fabricates health`() {
        val result = viewerDataUnavailable("servers.list")
        assertTrue(result.isError)
        val message = (result.content.single() as ToolContent.Text).text
        assertTrue(message.startsWith("operation_unavailable:"))
        assertTrue(message.contains("servers.list"))
        assertFalse(message.contains("healthy", ignoreCase = true))
    }
}
