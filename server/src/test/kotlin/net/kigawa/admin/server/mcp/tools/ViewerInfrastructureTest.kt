package net.kigawa.admin.server.mcp.tools

import kotlinx.serialization.json.Json
import net.kigawa.admin.server.InfraHostDto
import net.kigawa.admin.server.InfrastructureTopologyDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [#225] `infrastructure.get` は REST `GET /api/infrastructure` と同じ
 * `fetchInfrastructureHosts()` に接続している。
 */
class ViewerInfrastructureTest {
    private val decodeJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Test
    fun `format preserves hosts and degradation flags`() {
        val topology = InfrastructureTopologyDto(
            proxmoxConfigured = true,
            proxmoxReachable = true,
            hosts = listOf(
                InfraHostDto(name = "host4", online = true, cpuCores = 32, memoryBytes = 137438953472L)
            )
        )
        val text = formatInfrastructure(topology)
        val decoded = decodeJson.decodeFromString(InfrastructureTopologyDto.serializer(), text)
        assertTrue(decoded.proxmoxConfigured)
        assertEquals(1, decoded.hosts.size)
        assertEquals("host4", decoded.hosts.single().name)
        assertEquals(32, decoded.hosts.single().cpuCores)
    }

    @Test
    fun `format preserves unconfigured state`() {
        val text = formatInfrastructure(InfrastructureTopologyDto(proxmoxConfigured = false))
        val decoded = decodeJson.decodeFromString(InfrastructureTopologyDto.serializer(), text)
        assertFalse(decoded.proxmoxConfigured)
        assertTrue(decoded.hosts.isEmpty())
    }
}
