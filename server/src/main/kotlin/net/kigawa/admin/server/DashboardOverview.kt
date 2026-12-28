package net.kigawa.admin.server

import kotlinx.serialization.Serializable

/**
 * ダッシュボード概要 (#225)。
 *
 * REST に専用のダッシュボード endpoint は無いため、MCP の `dashboard.get` 用に
 * 既存の共有サービス (`fetchServerStatuses` / `fetchInfrastructureHosts`) の結果を
 * 集約する。捏造値は返さず、取得できた実データの集計のみを返す。
 */
@Serializable
data class DashboardOverviewDto(
    val generatedAtEpochSeconds: Long,
    val nodes: NodeSummaryDto,
    val physicalHosts: PhysicalHostOverviewDto,
)

/** Kubernetes ノードの状態サマリー。 */
@Serializable
data class NodeSummaryDto(
    val total: Int,
    val ready: Int,
    val notReady: Int,
    val schedulable: Int,
)

/** Proxmox 物理ホストの状態サマリー。未設定・到達不能はフラグで表す。 */
@Serializable
data class PhysicalHostOverviewDto(
    val configured: Boolean,
    val reachable: Boolean,
    val total: Int,
    val online: Int,
)

/** 共有サービス(k8s ノード状態・物理ホスト一覧)の取得結果から概要を集計する。 */
fun buildDashboardOverview(
    statuses: ServerStatusListDto,
    infrastructure: InfrastructureTopologyDto,
    nowEpochSeconds: Long,
): DashboardOverviewDto {
    val servers = statuses.servers
    val ready = servers.count { it.ready }
    val hosts = infrastructure.hosts
    return DashboardOverviewDto(
        generatedAtEpochSeconds = nowEpochSeconds,
        nodes = NodeSummaryDto(
            total = servers.size,
            ready = ready,
            notReady = servers.size - ready,
            schedulable = servers.count { it.schedulable },
        ),
        physicalHosts = PhysicalHostOverviewDto(
            configured = infrastructure.proxmoxConfigured,
            reachable = infrastructure.proxmoxReachable,
            total = hosts.size,
            online = hosts.count { it.online },
        ),
    )
}
