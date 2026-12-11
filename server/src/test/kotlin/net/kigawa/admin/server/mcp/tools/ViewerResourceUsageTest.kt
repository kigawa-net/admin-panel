package net.kigawa.admin.server.mcp.tools

import kotlinx.serialization.json.Json
import net.kigawa.admin.server.InfrastructureResourceUsageResponse
import net.kigawa.admin.server.K8sNodeUsageDto
import net.kigawa.admin.server.PhysicalHostUsageDto
import net.kigawa.admin.server.ResourceUsagePointDto
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [#225] `infrastructure.resourceUsage.get` は REST
 * `GET /api/infrastructure/resource-usage` と同じ
 * `fetchInfrastructureResourceUsage()` に接続している。
 */
class ViewerResourceUsageTest {
    private val decodeJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Test
    fun `format preserves range and usage maps`() {
        val usage = InfrastructureResourceUsageResponse(
            rangeMinutes = 60,
            physicalHosts = mapOf(
                "host4" to PhysicalHostUsageDto(
                    cpuPercent = listOf(ResourceUsagePointDto(1700000000L, 12.5)),
                    memGiB = listOf(ResourceUsagePointDto(1700000000L, 64.0)),
                    maxCpuCores = 32,
                    maxMemGiB = 128.0
                )
            ),
            k8sNodes = mapOf(
                "k8s-worker1" to K8sNodeUsageDto(
                    cpuCores = listOf(ResourceUsagePointDto(1700000000L, 2.5)),
                    memGiB = listOf(ResourceUsagePointDto(1700000000L, 8.0)),
                    cpuCapacityCores = 8,
                    memCapacityGiB = 32.0
                )
            )
        )
        val text = formatResourceUsage(usage)
        val decoded = decodeJson.decodeFromString(InfrastructureResourceUsageResponse.serializer(), text)
        assertEquals(60, decoded.rangeMinutes)
        assertEquals(12.5, decoded.physicalHosts.getValue("host4").cpuPercent.single().value)
        assertEquals(32, decoded.physicalHosts.getValue("host4").maxCpuCores)
        assertEquals(2.5, decoded.k8sNodes.getValue("k8s-worker1").cpuCores.single().value)
        assertEquals(8, decoded.k8sNodes.getValue("k8s-worker1").cpuCapacityCores)
    }
}
