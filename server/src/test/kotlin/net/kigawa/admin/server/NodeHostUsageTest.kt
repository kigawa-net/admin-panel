package net.kigawa.admin.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * node-exporter由来のホスト実測をノード単位へ寄せる処理の検証。
 * Prometheus実機への接続はCIではできないため、純粋関数を固定サンプルで検証する。
 */
class NodeHostUsageTest {

    private fun podName(index: Int) = "node-exporter-$index"

    @Test
    fun `pod series are keyed by node name from the mapping`() {
        val result = assembleNodeHostSeries(
            cpuByPod = mapOf(podName(1) to listOf(100L to 2.5, 200L to 3.0)),
            memByPod = mapOf(podName(1) to listOf(100L to 2147483648.0)),
            cpuCapacityCoresByPod = mapOf(podName(1) to 8.0),
            memCapacityBytesByPod = mapOf(podName(1) to 8589934592.0),
            podToNode = mapOf(podName(1) to "node-a")
        )

        assertEquals(setOf("node-a"), result.keys)
        val dto = result.getValue("node-a")
        assertEquals(listOf(100L, 200L), dto.cpuCores.map { it.timestampSeconds })
        assertEquals(listOf(2.5, 3.0), dto.cpuCores.map { it.value })
        // メモリはバイト→GiBに換算される
        assertEquals(2.0, dto.memGiB.single().value)
        assertEquals(8, dto.cpuCapacityCores)
        assertEquals(8.0, dto.memCapacityGiB!!, 1e-9)
    }

    @Test
    fun `pods without a node mapping are dropped`() {
        // ノードエクスポータ削除直後などで pod→node が解決できない系列は、
        // ノード名が不明なままノード単位の表示に混ぜない。
        val result = assembleNodeHostSeries(
            cpuByPod = mapOf(podName(1) to listOf(100L to 1.0), podName(2) to listOf(100L to 9.0)),
            memByPod = emptyMap(),
            cpuCapacityCoresByPod = emptyMap(),
            memCapacityBytesByPod = emptyMap(),
            podToNode = mapOf(podName(1) to "node-a")
        )

        assertEquals(setOf("node-a"), result.keys)
        assertNull(result.getValue("node-a").cpuCapacityCores)
    }

    @Test
    fun `cpu only or memory only pods are still reported`() {
        val result = assembleNodeHostSeries(
            cpuByPod = mapOf(podName(1) to listOf(100L to 1.0)),
            memByPod = mapOf(podName(2) to listOf(100L to 1073741824.0)),
            cpuCapacityCoresByPod = emptyMap(),
            memCapacityBytesByPod = emptyMap(),
            podToNode = mapOf(podName(1) to "node-a", podName(2) to "node-b")
        )

        assertEquals(setOf("node-a", "node-b"), result.keys)
        assertTrue(result.getValue("node-a").memGiB.isEmpty())
        assertTrue(result.getValue("node-b").cpuCores.isEmpty())
        assertEquals(1.0, result.getValue("node-b").memGiB.single().value)
    }

    @Test
    fun `empty mapping produces no series`() {
        val result = assembleNodeHostSeries(
            cpuByPod = mapOf(podName(1) to listOf(100L to 1.0)),
            memByPod = emptyMap(),
            cpuCapacityCoresByPod = emptyMap(),
            memCapacityBytesByPod = emptyMap(),
            podToNode = emptyMap()
        )

        assertTrue(result.isEmpty())
    }
}
