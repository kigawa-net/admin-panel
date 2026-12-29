package net.kigawa.admin.server.mcp.tools

import kotlinx.serialization.json.Json
import net.kigawa.admin.server.NetworkConnectionDto
import net.kigawa.admin.server.NetworkDeviceDto
import net.kigawa.admin.server.NetworkTopologyDto
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [#225] `network.topology.get` は REST `GET /api/network-topology` と同じ
 * `loadNetworkTopology()` に接続している。組織スコープの絞り込みも REST と同一。
 */
class ViewerNetworkTopologyTest {
    private val decodeJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Test
    fun `format preserves devices and connections`() {
        val topology = NetworkTopologyDto(
            devices = listOf(
                NetworkDeviceDto(
                    id = "k8s-worker1",
                    name = "k8s-worker1",
                    type = "worker",
                    ipAddress = "10.0.0.11",
                    purpose = "workload",
                    x = 100f,
                    y = 200f
                )
            ),
            connections = listOf(
                NetworkConnectionDto(fromId = "k8s-worker1", toId = "ionos", `interface` = "wg0")
            )
        )
        val text = formatNetworkTopology(topology)
        val decoded = decodeJson.decodeFromString(NetworkTopologyDto.serializer(), text)
        assertEquals(1, decoded.devices.size)
        assertEquals("10.0.0.11", decoded.devices.single().ipAddress)
        assertEquals("wg0", decoded.connections.single().`interface`)
    }
}
