package net.kigawa.admin.server

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * サーバー全体のリソース使用状況(全物理ホスト・全K8sノードそれぞれの集約)。
 *
 * 物理ホストとK8sノードは**別層の計測**のため、両者を合算せず並べて返す。
 * K8sノードの多くは物理ホスト上のVMとして動いており、合算すると同じハードウェアを
 * 2回数えてしまう(二重計上)から。物理側=ハードウェアの実消費、K8s側=ワークロードの
 * 消費として、それぞれの層の合計を表示する。
 */
@Serializable
data class FleetResourceTotals(
    /** Proxmox rrddata 由来の物理ホスト合計。データが無ければnull。 */
    @SerialName("physicalHosts") val physicalHosts: TotalSeries? = null,
    /** Prometheus(cAdvisor)由来のK8sノード合計。データが無ければnull。 */
    @SerialName("k8sNodes") val k8sNodes: TotalSeries? = null
)

/**
 * 全体(1つの層)の集約時系列。
 * 単位はどちらの層でも CPU=コア / メモリ=GiB で揃え、使用量÷容量で使用率を出せるようにする。
 */
@Serializable
data class TotalSeries(
    /** (UNIX秒, 使用コア数)の昇順リスト */
    @SerialName("cpuCores") val cpuCores: List<ResourceUsagePointDto> = emptyList(),
    /** (UNIX秒, 使用GiB)の昇順リスト */
    @SerialName("memGiB") val memGiB: List<ResourceUsagePointDto> = emptyList(),
    /** CPU容量の合計(コア)。容量を取得できた対象のみの部分合計で、1件も無ければnull。 */
    @SerialName("cpuCapacityCores") val cpuCapacityCores: Double? = null,
    /** メモリ容量の合計(GiB)。同上。 */
    @SerialName("memCapacityGiB") val memCapacityGiB: Double? = null,
    /** 集計に使ったホスト/ノードの数(いずれかの系列が空でないもの) */
    @SerialName("memberCount") val memberCount: Int = 0,
    @SerialName("memberNames") val memberNames: List<String> = emptyList()
)

/**
 * 各対象の時系列をタイムスタンプ単位で合算する。
 *
 * タイムスタンプが揃っていない対象は、その時刻にサンプルが無いものを合計に加えない
 * (欠測を0とみなさない)。グループ別集約(aggregateByKey)と同じ扱い。
 * Proxmox rrddata と Prometheus query_range はいずれもアラインした時刻刻みなので、
 * 通常は全対象のタイムスタンプが一致する。
 */
private fun sumByTimestamp(series: List<List<Pair<Long, Double>>>): List<ResourceUsagePointDto> =
    series.flatten()
        .groupBy { it.first }
        .map { (timestamp, points) -> ResourceUsagePointDto(timestamp, points.sumOf { it.second }) }
        .sortedBy { it.timestampSeconds }

/** 系列が空でない対象だけに絞る(空の対象は容量の分母にも使用量にも使わない)。 */
private fun <T> Map<String, T>.filterNotEmpty(select: (T) -> List<ResourceUsagePointDto>): Map<String, T> =
    entries.filter { select(it.value).isNotEmpty() }.associate { it.key to it.value }

/**
 * 全K8sノードのCPU(コア)・メモリ(GiB)を合算する。
 * 集計対象が1つもなければnull(呼び出し側で表示を出さない)。
 */
internal fun aggregateK8sTotals(series: Map<String, K8sNodeUsageDto>): TotalSeries? {
    val cpuMembers = series.filterNotEmpty { it.cpuCores }
    val memMembers = series.filterNotEmpty { it.memGiB }
    val active = (cpuMembers.keys + memMembers.keys)
    if (active.isEmpty()) return null

    // 容量は系列が在る対象だけを分母にする(使用量と分母の母集団を揃える)。
    val cpuCaps = cpuMembers.values.mapNotNull { it.cpuCapacityCores }
    val memCaps = memMembers.values.mapNotNull { it.memCapacityGiB }

    return TotalSeries(
        cpuCores = sumByTimestamp(cpuMembers.values.map { s -> s.cpuCores.map { it.timestampSeconds to it.value } }),
        memGiB = sumByTimestamp(memMembers.values.map { s -> s.memGiB.map { it.timestampSeconds to it.value } }),
        cpuCapacityCores = cpuCaps.sum().takeIf { cpuCaps.isNotEmpty() }?.toDouble(),
        memCapacityGiB = memCaps.sum().takeIf { memCaps.isNotEmpty() },
        memberCount = active.size,
        memberNames = active.sorted()
    )
}

/**
 * 全物理ホストのCPU(コア)・メモリ(GiB)を合算する。
 *
 * Proxmoxの rrddata `cpu` は「そのホストの全コアに対する割合(0..1)」で、ホストごとに
 * 分母のコア数が違うため、そのまま百分率を足すと意味が無い。コア数に換算してから合算し、
 * 容量(全コア数)と揃えて使用率を出せるようにする。
 *
 * 容量(maxCpuCores / maxMemGiB)が取れないホストはCPU・メモリそれぞれの合計から除く。
 * 集計対象が1つもなければnull。
 */
internal fun aggregatePhysicalHostTotals(series: Map<String, PhysicalHostUsageDto>): TotalSeries? {
    val cpuMembers = series.filter { it.value.cpuPercent.isNotEmpty() && (it.value.maxCpuCores ?: 0) > 0 }
    val memMembers = series.filterNotEmpty { it.memGiB }
    val active = (cpuMembers.keys + memMembers.keys)
    if (active.isEmpty()) return null

    val cpuCoresSeries = cpuMembers.values.mapNotNull { host ->
        val cores = host.maxCpuCores ?: return@mapNotNull null
        host.cpuPercent.map { it.timestampSeconds to it.value / 100.0 * cores }
    }
    val cpuCaps = cpuMembers.values.mapNotNull { it.maxCpuCores }.map { it.toDouble() }
    val memCaps = memMembers.values.mapNotNull { it.maxMemGiB }

    return TotalSeries(
        cpuCores = sumByTimestamp(cpuCoresSeries),
        memGiB = sumByTimestamp(memMembers.values.map { s -> s.memGiB.map { it.timestampSeconds to it.value } }),
        cpuCapacityCores = cpuCaps.sum().takeIf { cpuCaps.isNotEmpty() },
        memCapacityGiB = memCaps.sum().takeIf { memCaps.isNotEmpty() },
        memberCount = active.size,
        memberNames = active.sorted()
    )
}
