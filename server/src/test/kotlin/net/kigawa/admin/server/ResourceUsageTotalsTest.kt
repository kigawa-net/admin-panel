package net.kigawa.admin.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * サーバー全体(層ごと)のリソース集約の検証。Proxmox/Prometheus実機への接続は
 * CIではできないため、純粋関数を固定サンプルで検証する。
 */
class ResourceUsageTotalsTest {

    private fun point(timestampSeconds: Long, value: Double) = ResourceUsagePointDto(timestampSeconds, value)

    @Test
    fun `physical hosts are summed in cores not percent`() {
        // ホストA: 8コアで50% = 4コア / ホストB: 16コアで25% = 4コア → 合計8コア(容量24コア)
        val series = mapOf(
            "pve-a" to PhysicalHostUsageDto(
                cpuPercent = listOf(point(100, 50.0)),
                memGiB = listOf(point(100, 4.0)),
                maxCpuCores = 8,
                maxMemGiB = 32.0
            ),
            "pve-b" to PhysicalHostUsageDto(
                cpuPercent = listOf(point(100, 25.0)),
                memGiB = listOf(point(100, 12.0)),
                maxCpuCores = 16,
                maxMemGiB = 64.0
            )
        )

        val total = aggregatePhysicalHostTotals(series)!!

        assertEquals(2, total.memberCount)
        assertEquals(listOf("pve-a", "pve-b"), total.memberNames)
        assertEquals(8.0, total.cpuCores.single().value)
        assertEquals(24.0, total.cpuCapacityCores)
        assertEquals(16.0, total.memGiB.single().value)
        assertEquals(96.0, total.memCapacityGiB)
    }

    @Test
    fun `physical host without cpu cores is excluded from cpu total but kept for memory`() {
        // 容量不明のホストはCPUの分母にも分子にも入れない(使用率が水増しされない)。
        val series = mapOf(
            "pve-a" to PhysicalHostUsageDto(
                cpuPercent = listOf(point(100, 100.0)),
                memGiB = listOf(point(100, 4.0)),
                maxCpuCores = 4,
                maxMemGiB = 16.0
            ),
            "pve-b" to PhysicalHostUsageDto(
                cpuPercent = listOf(point(100, 100.0)),
                memGiB = listOf(point(100, 8.0)),
                maxCpuCores = null,
                maxMemGiB = null
            )
        )

        val total = aggregatePhysicalHostTotals(series)!!

        assertEquals(4.0, total.cpuCores.single().value)
        assertEquals(4.0, total.cpuCapacityCores)
        assertEquals(12.0, total.memGiB.single().value)
        // メモリ容量が取れたホストだけの合計
        assertEquals(16.0, total.memCapacityGiB)
        // 使用量があるホストは2台とも数える
        assertEquals(2, total.memberCount)
    }

    @Test
    fun `missing timestamps are not treated as zero`() {
        // pve-b が時刻100のサンプルを持たない場合、時刻100はAだけの値になる(0埋めしない)。
        val series = mapOf(
            "pve-a" to PhysicalHostUsageDto(
                cpuPercent = listOf(point(100, 50.0), point(200, 50.0)),
                maxCpuCores = 8,
                maxMemGiB = 16.0
            ),
            "pve-b" to PhysicalHostUsageDto(
                cpuPercent = listOf(point(200, 50.0)),
                maxCpuCores = 8,
                maxMemGiB = 16.0
            )
        )

        val total = aggregatePhysicalHostTotals(series)!!

        assertEquals(listOf(100L, 200L), total.cpuCores.map { it.timestampSeconds })
        assertEquals(4.0, total.cpuCores[0].value)
        assertEquals(8.0, total.cpuCores[1].value)
        assertEquals(16.0, total.cpuCapacityCores)
    }

    @Test
    fun `k8s nodes are summed with capacity`() {
        val series = mapOf(
            "node-a" to K8sNodeUsageDto(
                cpuCores = listOf(point(100, 1.5)),
                memGiB = listOf(point(100, 3.0)),
                cpuCapacityCores = 8,
                memCapacityGiB = 16.0
            ),
            "node-b" to K8sNodeUsageDto(
                cpuCores = listOf(point(100, 2.5)),
                memGiB = listOf(point(100, 5.0)),
                cpuCapacityCores = 8,
                memCapacityGiB = 16.0
            )
        )

        val total = aggregateK8sTotals(series)!!

        assertEquals(4.0, total.cpuCores.single().value)
        assertEquals(16.0, total.cpuCapacityCores)
        assertEquals(8.0, total.memGiB.single().value)
        assertEquals(32.0, total.memCapacityGiB)
        assertEquals(2, total.memberCount)
    }

    @Test
    fun `capacity is null when no member exposes it`() {
        val series = mapOf(
            "node-a" to K8sNodeUsageDto(cpuCores = listOf(point(100, 1.0)))
        )

        val total = aggregateK8sTotals(series)!!

        assertNull(total.cpuCapacityCores)
        assertNull(total.memCapacityGiB)
        assertEquals(1, total.memberCount)
    }

    @Test
    fun `empty input produces no totals`() {
        assertNull(aggregateK8sTotals(emptyMap()))
        assertNull(aggregatePhysicalHostTotals(emptyMap()))
        // 系列が全て空のホストだけでも集計対象にならない
        assertNull(
            aggregatePhysicalHostTotals(
                mapOf("pve-a" to PhysicalHostUsageDto(maxCpuCores = 8, maxMemGiB = 16.0))
            )
        )
    }

    @Test
    fun `totals serialize into the resource usage response`() {
        val response = InfrastructureResourceUsageResponse(
            rangeMinutes = 60,
            totals = FleetResourceTotals(k8sNodes = aggregateK8sTotals(emptyMap()))
        )
        assertNull(response.totals.k8sNodes)
        assertTrue(response.totals.physicalHosts == null)
    }
}
