package net.kigawa.admin.server

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.URLBuilder
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * トラフィック時系列の取得処理 (#225)。
 *
 * もともと `Application.kt` の private 関数だったものを service 層へ切り出し、
 * REST (`GET /api/traffic`) と MCP (`dashboard.getTraffic`) で共有する。
 * Prometheus への到達可否で結果が変わるだけで、引数や秘密値を扱わない。
 */
@Serializable
data class TrafficPoint(
    @SerialName("timestampSeconds") val timestampSeconds: Long,
    @SerialName("rxBitsPerSecond") val rxBitsPerSecond: Double,
    @SerialName("txBitsPerSecond") val txBitsPerSecond: Double
)

@Serializable
data class TrafficResponse(
    @SerialName("rangeMinutes") val rangeMinutes: Int,
    @SerialName("series") val series: List<TrafficPoint>
)

@Serializable
internal data class PrometheusQueryRangeResponse(
    val status: String? = null,
    val data: PrometheusData? = null
)

@Serializable
internal data class PrometheusData(
    val resultType: String? = null,
    val result: List<PrometheusResult> = emptyList()
)

@Serializable
internal data class PrometheusResult(
    val metric: Map<String, String> = emptyMap(),
    val values: List<JsonElement> = emptyList()
)

internal suspend fun queryTraffic(client: HttpClient, rangeMinutes: Int): TrafficResponse {
    val endSeconds = System.currentTimeMillis() / 1000
    val startSeconds = endSeconds - rangeMinutes * 60L
    // Aim for roughly one data point per step, capped to keep the response small.
    val step = (rangeMinutes * 60 / 120).coerceAtLeast(15)

    val rx = queryRange(
        client,
        query = "sum(rate(node_network_receive_bytes_total{device=\"wg0\"}[5m])) * 8",
        start = startSeconds,
        end = endSeconds,
        step = step
    )
    val tx = queryRange(
        client,
        query = "sum(rate(node_network_transmit_bytes_total{device=\"wg0\"}[5m])) * 8",
        start = startSeconds,
        end = endSeconds,
        step = step
    )

    val rxByTime = rx.toMap()
    val txByTime = tx.toMap()
    val timestamps = (rxByTime.keys + txByTime.keys).toSortedSet()

    val series = timestamps.map { timestamp ->
        TrafficPoint(
            timestampSeconds = timestamp,
            rxBitsPerSecond = rxByTime[timestamp] ?: 0.0,
            txBitsPerSecond = txByTime[timestamp] ?: 0.0
        )
    }

    return TrafficResponse(rangeMinutes = rangeMinutes, series = series)
}

internal suspend fun queryRange(
    client: HttpClient,
    query: String,
    start: Long,
    end: Long,
    step: Int
): List<Pair<Long, Double>> {
    val url = URLBuilder("$prometheusUrl/api/v1/query_range").apply {
        parameters.append("query", query)
        parameters.append("start", start.toString())
        parameters.append("end", end.toString())
        parameters.append("step", "${step}s")
    }.buildString()

    val response = client.get(url).body<PrometheusQueryRangeResponse>()
    val firstSeries = response.data?.result?.firstOrNull() ?: return emptyList()

    return firstSeries.values.mapNotNull { element ->
        val pair = element.jsonArray
        val timestamp = pair.getOrNull(0)?.jsonPrimitive?.doubleOrNull?.toLong() ?: return@mapNotNull null
        val value = pair.getOrNull(1)?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@mapNotNull null
        timestamp to value
    }
}

/**
 * 物理ホスト(Proxmox rrddata)とK8sノード(cAdvisor/Prometheus)の利用量を
 * 並列取得して束ねる (#225)。
 *
 * もともと `GET /api/infrastructure/resource-usage` の route 内にあった
 * 合成処理で、REST と MCP (`infrastructure.resourceUsage.get`) で共有する。
 */
internal suspend fun fetchInfrastructureResourceUsage(rangeMinutes: Int): InfrastructureResourceUsageResponse {
    val (physicalHosts, k8sNodes, nodeHosts) = coroutineScope {
        val physicalDeferred = async { fetchPhysicalHostUsage(rangeMinutes) }
        val k8sDeferred = async { fetchNodeResourceUsageSeries(rangeMinutes) }
        // node-exporter由来のホスト実測。失敗しても既存の表示には影響させない。
        val nodeHostsDeferred = async {
            try {
                fetchNodeHostUsageSeries(rangeMinutes)
            } catch (e: Exception) {
                emptyMap()
            }
        }
        Triple(physicalDeferred.await(), k8sDeferred.await(), nodeHostsDeferred.await())
    }

    return InfrastructureResourceUsageResponse(
        rangeMinutes = rangeMinutes,
        physicalHosts = physicalHosts,
        k8sNodes = k8sNodes,
        nodeHosts = nodeHosts,
        // サーバー全体のサマリー(層ごとの合算)。内訳と同時に計算するため
        // フロントは追加のAPI呼び出しを増やさない。
        totals = FleetResourceTotals(
            physicalHosts = aggregatePhysicalHostTotals(physicalHosts),
            k8sNodes = aggregateK8sTotals(k8sNodes)
        )
    )
}
