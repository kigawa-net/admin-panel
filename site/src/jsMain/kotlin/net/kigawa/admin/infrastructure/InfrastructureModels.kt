package net.kigawa.admin.infrastructure

import com.varabyte.kobweb.compose.ui.graphics.Colors
import kotlinx.serialization.Serializable
import net.kigawa.admin.servers.ServerStatus
import org.jetbrains.compose.web.css.CSSColorValue
import org.jetbrains.compose.web.css.Color

@Serializable
data class InfraVm(
    val vmid: Int,
    val name: String,
    val status: String,
    val cpuCores: Int? = null,
    val memoryBytes: Long? = null,
    val matchedNode: ServerStatus? = null
)

@Serializable
data class InfraDisk(
    val devpath: String,
    val model: String,
    val type: String,
    val sizeBytes: Long? = null,
    val health: String? = null
)

@Serializable
data class InfraPciDevice(
    val name: String,
    val vendor: String? = null
)

/** ホストの基本情報のみ(高速パス、/api/infrastructure、/nodes呼び出し1回で完結)。
 * ノードごとに追加呼び出しが必要なハードウェア詳細・VM/ディスク/PCIはいずれも
 * InfraHostDetails(/api/infrastructure/details)側で非同期に読み込む(issue #118)。 */
@Serializable
data class InfraHost(
    val name: String,
    val online: Boolean,
    val cpuCores: Int? = null,
    val memoryBytes: Long? = null
)

@Serializable
data class InfrastructureTopology(
    val proxmoxConfigured: Boolean,
    val proxmoxReachable: Boolean = true,
    val hosts: List<InfraHost> = emptyList()
)

@Serializable
data class InfraHostDetails(
    val disks: List<InfraDisk> = emptyList(),
    val pciDevices: List<InfraPciDevice> = emptyList(),
    val vms: List<InfraVm> = emptyList(),
    val cpuModel: String? = null,
    val cpuSockets: Int? = null,
    val cpuPhysicalCores: Int? = null,
    val kernelVersion: String? = null,
    val pveVersion: String? = null,
    val rootfsTotalBytes: Long? = null,
    val rootfsUsedBytes: Long? = null
)

/** nodes/{node}/status 由来のハードウェア情報のみ(issue #158の細粒度取得用)。 */
@Serializable
data class InfraHostHwStatus(
    val cpuModel: String? = null,
    val cpuSockets: Int? = null,
    val cpuPhysicalCores: Int? = null,
    val kernelVersion: String? = null,
    val pveVersion: String? = null,
    val rootfsTotalBytes: Long? = null,
    val rootfsUsedBytes: Long? = null
)

/** PCIeスロット1件分(admin-panel#156)。 */
@Serializable
data class PciSlotInfo(
    val designation: String,
    val type: String? = null,
    val width: String? = null,
    val usage: String? = null,
    val free: Boolean = false
)

/** メモリスロット1件分(admin-panel#156)。 */
@Serializable
data class MemorySlotInfo(
    val locator: String,
    val sizeMb: Long? = null,
    val memType: String? = null,
    val speed: String? = null,
    val free: Boolean = false
)

@Serializable
data class DiskBayDisk(
    val name: String,
    val sizeBytes: Long? = null,
    val model: String? = null
)

@Serializable
data class DiskBayInfo(
    val totalBays: Int? = null,
    val populated: List<DiskBayDisk> = emptyList(),
    val freeBays: Int? = null
)

/** ホストの空きスロット調査結果(admin-panel#156)。 */
@Serializable
data class HostSlotInventory(
    val sshReachable: Boolean = true,
    val pciSlots: List<PciSlotInfo> = emptyList(),
    val memorySlots: List<MemorySlotInfo> = emptyList(),
    val diskBays: DiskBayInfo = DiskBayInfo(),
    /** 仮想マシン上と判定された場合は真。物理スロットの概念がないため表示を抑止する。 */
    val virtualized: Boolean = false,
    val systemProduct: String? = null
)

/** マウントポイント別ディスク使用率(admin-panel#148、SSH+df由来)。 */
@Serializable
data class DiskUsage(
    val mountpoint: String,
    val sizeBytes: Long,
    val usedBytes: Long,
    val availBytes: Long,
    val percent: Int
)

/** リソース使用量グラフの1サンプル(issue #132)。 */
@Serializable
data class ResourceUsagePoint(
    val timestampSeconds: Long,
    val value: Double
)

/** 物理ホスト(Proxmoxノード)のグラフ用時系列(issue #132)。 */
@Serializable
data class PhysicalHostUsageSeries(
    val cpuPercent: List<ResourceUsagePoint> = emptyList(),
    val memGiB: List<ResourceUsagePoint> = emptyList(),
    val maxCpuCores: Int? = null,
    val maxMemGiB: Double? = null
)

/** K8sノード1台分のグラフ用時系列(issue #132)。 */
@Serializable
data class K8sNodeUsageSeries(
    val cpuCores: List<ResourceUsagePoint> = emptyList(),
    val memGiB: List<ResourceUsagePoint> = emptyList(),
    val cpuCapacityCores: Int? = null,
    val memCapacityGiB: Double? = null
)

/**
 * サーバー全体(全物理ホスト / 全K8sノード)の集約時系列。
 * 物理ホストとK8sノードは別層の計測(K8sノードの多くは物理ホスト上のVM)のため、
 * 合算せず並べて返す。単位はどちらも CPU=コア / メモリ=GiB で揃えている。
 */
@Serializable
data class TotalSeries(
    val cpuCores: List<ResourceUsagePoint> = emptyList(),
    val memGiB: List<ResourceUsagePoint> = emptyList(),
    /** 容量を取得できた対象のみの部分合計。1件も無ければnull。 */
    val cpuCapacityCores: Double? = null,
    val memCapacityGiB: Double? = null,
    /** 集計に使ったホスト/ノードの数 */
    val memberCount: Int = 0,
    val memberNames: List<String> = emptyList()
)

/** /api/infrastructure/resource-usage のレスポンス(issue #132)。 */
@Serializable
data class ResourceUsageResponse(
    val rangeMinutes: Int,
    val physicalHosts: Map<String, PhysicalHostUsageSeries> = emptyMap(),
    val k8sNodes: Map<String, K8sNodeUsageSeries> = emptyMap(),
    /** ノードごとのホスト実測(node-exporter)。k8sNodes(cAdvisor)とは母集団が違い、
     * コンテナ外の消費まで含む。取得できなければ空。 */
    val nodeHosts: Map<String, K8sNodeUsageSeries> = emptyMap(),
    /** サーバー全体のサマリー(層ごとの合算)。詳細な内訳と同一レスポンスで届く。 */
    val totals: FleetResourceTotals = FleetResourceTotals()
)

/**
 * ノード単位の系列を1つの合計系列へ寄せる。
 *
 * いずれも同じ `query_range` の結果なのでタイムスタンプは全ノードで一致し、そのまま合算できる
 * (欠測の0埋めはしない)。容量は系列が在るノードのみの部分合計。
 */
fun aggregateNodeSeries(series: Map<String, K8sNodeUsageSeries>): TotalSeries? {
    val cpuMembers = series.filter { it.value.cpuCores.isNotEmpty() }
    val memMembers = series.filter { it.value.memGiB.isNotEmpty() }
    val active = cpuMembers.keys + memMembers.keys
    if (active.isEmpty()) return null

    fun sumByTimestamp(points: List<List<ResourceUsagePoint>>): List<ResourceUsagePoint> =
        points.flatten()
            .groupBy { it.timestampSeconds }
            .map { (timestamp, ps) -> ResourceUsagePoint(timestamp, ps.sumOf { it.value }) }
            .sortedBy { it.timestampSeconds }

    val cpuCaps = cpuMembers.values.mapNotNull { it.cpuCapacityCores }
    val memCaps = memMembers.values.mapNotNull { it.memCapacityGiB }
    return TotalSeries(
        cpuCores = sumByTimestamp(cpuMembers.values.map { it.cpuCores }),
        memGiB = sumByTimestamp(memMembers.values.map { it.memGiB }),
        cpuCapacityCores = cpuCaps.sum().takeIf { cpuCaps.isNotEmpty() }?.toDouble(),
        memCapacityGiB = memCaps.sum().takeIf { memCaps.isNotEmpty() },
        memberCount = active.size,
        memberNames = active.sorted()
    )
}

/** サーバー全体のリソース使用状況(層ごとの集約)。 */
@Serializable
data class FleetResourceTotals(
    val physicalHosts: TotalSeries? = null,
    val k8sNodes: TotalSeries? = null
)

/** グルーピングされた1系列分の集約値(issue #147)。 */
@Serializable
data class GroupedSeries(
    val cpuCores: List<ResourceUsagePoint> = emptyList(),
    val memGiB: List<ResourceUsagePoint> = emptyList(),
    val nodeCount: Int,
    val nodeNames: List<String> = emptyList(),
    val cpuCapacityCores: Double? = null,
    val memCapacityGiB: Double? = null
)

/** グルーピングされたリソース使用量レスポンス(issue #147)。 */
@Serializable
data class GroupedResourceUsageResponse(
    val rangeMinutes: Int,
    val byRole: Map<String, GroupedSeries> = emptyMap(),
    val byPciType: Map<String, GroupedSeries> = emptyMap(),
    val byPhysicalHost: Map<String, GroupedSeries> = emptyMap()
)

/**
 * ディスク使用率に応じた表示色(admin-panel#148)。80%以上で既存の注意色、
 * 90%以上で既存の危険色(赤)を使う。通常値は他の使用量表示と同じグレー。
 */
fun usagePercentColor(percent: Int): CSSColorValue = when {
    percent >= 90 -> Color("#E34948")
    percent >= 80 -> Color("#8A6D00")
    else -> Colors.Gray
}

/** バイト数を読みやすいGiB表記に変換する。 */
fun formatBytesAsGiB(bytes: Long?): String {
    if (bytes == null) return "-"
    val gib = bytes / 1024.0 / 1024.0 / 1024.0
    val rounded = kotlin.math.round(gib * 10) / 10.0
    return "$rounded GiB"
}
