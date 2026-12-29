package net.kigawa.admin.server.mcp.tools

import kotlinx.serialization.json.Json
import net.kigawa.admin.server.DashboardOverviewDto
import net.kigawa.admin.server.InfraHostDto
import net.kigawa.admin.server.InfrastructureTopologyDto
import net.kigawa.admin.server.ServerStatusDto
import net.kigawa.admin.server.ServerStatusListDto
import net.kigawa.admin.server.buildDashboardOverview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [#225] `dashboard.get` は K8s ノード状態と物理ホスト一覧の共有サービス結果を集計する。
 * 取得できた実データの集計のみで、捏造値は返さない。
 */
class ViewerDashboardTest {
    private val decodeJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun status(name: String, ready: Boolean, schedulable: Boolean = ready) = ServerStatusDto(
        id = name,
        name = name,
        role = "WORKER",
        ready = ready,
        schedulable = schedulable,
        kubeletVersion = "v1.35.0",
        osImage = "Ubuntu 24.04",
        cpuCapacity = "8",
        memoryCapacity = "32Gi",
        podCount = 10,
        podCapacity = 110,
    )

    @Test
    fun `aggregates node and host summaries from real data`() {
        val overview = buildDashboardOverview(
            statuses = ServerStatusListDto(
                servers = listOf(
                    status("k8s1", ready = true),
                    status("k8s2", ready = true),
                    status("k8s-worker3", ready = false, schedulable = false),
                )
            ),
            infrastructure = InfrastructureTopologyDto(
                proxmoxConfigured = true,
                proxmoxReachable = true,
                hosts = listOf(
                    InfraHostDto(name = "host4", online = true),
                    InfraHostDto(name = "host5", online = false),
                )
            ),
            nowEpochSeconds = 1700000000L,
        )
        assertTrue(overview.nodes.total == 3)
        assertTrue(overview.nodes.ready == 2)
        assertTrue(overview.nodes.notReady == 1)
        assertTrue(overview.nodes.schedulable == 2)
        assertTrue(overview.physicalHosts.configured)
        assertTrue(overview.physicalHosts.reachable)
        assertTrue(overview.physicalHosts.total == 2)
        assertTrue(overview.physicalHosts.online == 1)
        assertTrue(overview.generatedAtEpochSeconds == 1700000000L)
    }

    @Test
    fun `unconfigured proxmox is reported without fabrication`() {
        val overview = buildDashboardOverview(
            statuses = ServerStatusListDto(servers = emptyList()),
            infrastructure = InfrastructureTopologyDto(proxmoxConfigured = false),
            nowEpochSeconds = 1700000001L,
        )
        assertTrue(overview.nodes.total == 0)
        assertFalse(overview.physicalHosts.configured)
        assertTrue(overview.physicalHosts.total == 0)
        assertTrue(overview.physicalHosts.online == 0)
    }

    @Test
    fun `format round-trips dashboard overview`() {
        val overview = buildDashboardOverview(
            statuses = ServerStatusListDto(servers = listOf(status("k8s1", ready = true))),
            infrastructure = InfrastructureTopologyDto(proxmoxConfigured = true),
            nowEpochSeconds = 1700000002L,
        )
        val text = formatDashboardOverview(overview)
        val decoded = decodeJson.decodeFromString(DashboardOverviewDto.serializer(), text)
        assertEquals(overview, decoded)
        assertFalse(text.contains("token", ignoreCase = true))
    }
}
