package net.kigawa.admin.server

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("PrometheusMetrics")

// prometheusUrlと、PrometheusInstantQueryResponse等のDTOはNetworkTopology.ktで定義済み
// (接続線取得でも使われている同じクラスタ内Prometheus)。
//
// ノードごとの使用量には2つのデータ源がある:
//   - kubelet(cAdvisor): コンテナ(kubepods配下)単位。Podの消費は分かるが、OS・システム
//     プロセスなどコンテナ外の消費は含まれない。既存の k8sNodes はこちら。
//   - node-exporter(DaemonSet、job="kubernetes-pods"): ホスト全体の/proc/stat・
//     /proc/meminfo。実機の消費がそのまま取れる。nodeHosts はこちら。
// 両者は母集団が違うため合算せず、別々の系列として返す(差分=コンテナ外の消費)。

data class NodeResourceUsage(val cpuUsageCores: Double?, val memoryUsageBytes: Long?)

/**
 * ノードの容量情報(CPUコア数、メモリバイト数)。
 */
data class NodeCapacity(val cpuCores: Int, val memoryBytes: Long)

/**
 * K8sノードごとのグラフ用時系列(issue #132)。cpuCores/memGiBはそれぞれ
 * (UNIX秒タイムスタンプ, 値)の昇順リスト。
 */
data class NodeResourceUsageSeries(
    val cpuCores: List<Pair<Long, Double>> = emptyList(),
    val memGiB: List<Pair<Long, Double>> = emptyList()
)

@Serializable
private data class PrometheusRangeResponse(
    val status: String? = null,
    val data: PrometheusRangeData? = null
)

@Serializable
private data class PrometheusRangeData(
    val resultType: String? = null,
    val result: List<PrometheusRangeResult> = emptyList()
)

@Serializable
private data class PrometheusRangeResult(
    val metric: Map<String, String> = emptyMap(),
    val values: List<JsonElement> = emptyList()
)

private fun buildPrometheusHttpClient(): HttpClient = HttpClient(CIO) {
    // 以前はこのクライアントにContentNegotiationが無く、body<PrometheusInstantQueryResponse>()
    // が常にNoTransformationFoundExceptionで失敗していた(issue #132の調査で発覚)。
    // 既存の表示は「取得失敗→容量のみ」へフォールバックしていたため気づかれなかったが、
    // fetchNodeResourceUsage()は常に空を返していた。グラフ用のquery_rangeでも同じクライアントを
    // 使うため、ここで必ずJSONデシリアライズできるようにしておく。
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = true })
    }
    install(HttpTimeout) {
        requestTimeoutMillis = 10_000
        connectTimeoutMillis = 5_000
    }
}

/**
 * ノードごとの実際のCPU使用コア数・メモリ使用量(バイト)を返す。Prometheus自体に
 * 到達できない、あるいはクエリが失敗した場合は空マップを返し、呼び出し側は既存の
 * capacity(割当容量)のみの表示にフォールバックする(サーバー管理画面全体は失敗させない)。
 */
suspend fun fetchNodeResourceUsage(): Map<String, NodeResourceUsage> {
    val client = buildPrometheusHttpClient()
    try {
        val (cpuByNode, memByNode) = coroutineScope {
            val cpuDeferred = async<Map<String, Double>> {
                queryPrometheusVector(
                    client,
                    "sum by (node) (rate(container_cpu_usage_seconds_total{container!=\"\",container!=\"POD\"}[5m]))"
                )
            }
            val memDeferred = async<Map<String, Double>> {
                queryPrometheusVector(
                    client,
                    "sum by (node) (container_memory_working_set_bytes{container!=\"\",container!=\"POD\"})"
                )
            }
            cpuDeferred.await() to memDeferred.await()
        }

        val nodeNames = cpuByNode.keys + memByNode.keys
        return nodeNames.associateWith { node ->
            NodeResourceUsage(
                cpuUsageCores = cpuByNode[node],
                memoryUsageBytes = memByNode[node]?.toLong()
            )
        }
    } finally {
        client.close()
    }
}

/**
 * ノードごとのCPU/メモリ使用量の時系列をquery_rangeで取得する(issue #132)。
 * グラフ表示はPrometheus自体の障害時に失敗させないため、片方のクエリが失敗した場合は
 * そのシリーズのみ空にする。
 * また、Kubernetes APIからノードの容量情報(CPU/メモリ容量)も取得して含める(issue #157)。
 */
suspend fun fetchNodeResourceUsageSeries(rangeMinutes: Int): Map<String, K8sNodeUsageDto> {
    val client = buildPrometheusHttpClient()
    try {
        val endSeconds = System.currentTimeMillis() / 1000
        val startSeconds = endSeconds - rangeMinutes * 60L
        // トラフィック時系列と同じく、最大120点程度に抑える(クライアント側の描画を軽く保つ)。
        val step = (rangeMinutes * 60 / 120).coerceAtLeast(15)

        return coroutineScope {
            val cpuDeferred = async {
                queryRangeNodeMap(
                    client,
                    "sum by (node) (rate(container_cpu_usage_seconds_total{container!=\"\",container!=\"POD\"}[5m]))",
                    startSeconds, endSeconds, step
                )
            }
            val memDeferred = async {
                queryRangeNodeMap(
                    client,
                    "sum by (node) (container_memory_working_set_bytes{container!=\"\",container!=\"POD\"})",
                    startSeconds, endSeconds, step
                )
            }
            val capacityDeferred = async {
                fetchNodeCapacityFromK8s()
            }
            val cpuByNode = cpuDeferred.await()
            val memByNode = memDeferred.await()
            val capacityByNode = capacityDeferred.await()

            val nodeNames = cpuByNode.keys + memByNode.keys + capacityByNode.keys
            nodeNames.associateWith { node: String ->
                val cpuPoints = cpuByNode[node].orEmpty()
                val memPoints = memByNode[node].orEmpty().map { (t, v) -> t to v / 1073741824.0 }
                val capacity = capacityByNode[node]
                K8sNodeUsageDto(
                    cpuCores = cpuPoints.map { (t, v) -> ResourceUsagePointDto(t, v) },
                    memGiB = memPoints.map { (t, v) -> ResourceUsagePointDto(t, v) },
                    cpuCapacityCores = capacity?.cpuCores,
                    memCapacityGiB = capacity?.memoryBytes?.let { it / 1073741824.0 }
                )
            }
        }
    } finally {
        client.close()
    }
}

/**
 * K8sノードごとのグラフ用時系列(issue #132)。cpuCores/memGiBはそれぞれ
 * (UNIX秒タイムスタンプ, 値)の昇順リスト。
 */

private suspend fun queryPrometheusVector(
    client: HttpClient,
    query: String,
    /** 結果のキーに使うメトリクスラベル(既定 "node"、node-exporter系は "kubernetes_pod_name")。 */
    label: String = "node"
): Map<String, Double> {
    val url = URLBuilder("$prometheusUrl/api/v1/query").apply {
        parameters.append("query", query)
    }.buildString()

    return try {
        val response = client.get(url).body<PrometheusInstantQueryResponse>()
        if (response.status != "success") {
            logger.warn("Prometheus query returned non-success status: $query")
            return emptyMap()
        }
        response.data?.result.orEmpty().mapNotNull { result ->
            val key = result.metric[label] ?: return@mapNotNull null
            val value = result.value.getOrNull(1)?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@mapNotNull null
            key to value
        }.toMap()
    } catch (e: Exception) {
        logger.warn("Prometheus query failed: ${e::class.qualifiedName}: ${e.message}")
        emptyMap()
    }
}

/**
 * ラベル2つを対にした即時クエリ(node-exporterの pod名 → ノード名の解決用)。
 * `kube_pod_info` のように1シリーズから2ラベルを取り出す。
 */
private suspend fun queryPrometheusLabelPairs(
    client: HttpClient,
    query: String,
    keyLabel: String,
    valueLabel: String
): Map<String, String> {
    val url = URLBuilder("$prometheusUrl/api/v1/query").apply {
        parameters.append("query", query)
    }.buildString()

    return try {
        val response = client.get(url).body<PrometheusInstantQueryResponse>()
        if (response.status != "success") {
            logger.warn("Prometheus query returned non-success status: $query")
            return emptyMap()
        }
        response.data?.result.orEmpty().mapNotNull { result ->
            val key = result.metric[keyLabel] ?: return@mapNotNull null
            val value = result.metric[valueLabel] ?: return@mapNotNull null
            key to value
        }.toMap()
    } catch (e: Exception) {
        logger.warn("Prometheus query failed: ${e::class.qualifiedName}: ${e.message}")
        emptyMap()
    }
}

/**
 * K8sノードの容量情報(CPUコア数、メモリバイト数)をKubernetes APIから取得する(issue #157)。
 */
suspend fun fetchNodeCapacityFromK8s(): Map<String, NodeCapacity> {
    val apiServerUrl = inClusterApiServerUrl() ?: return emptyMap()
    val token = readServiceAccountToken() ?: return emptyMap()
    val client = buildKubernetesHttpClient() ?: return emptyMap()

    return try {
        val nodeList = client.get("$apiServerUrl/api/v1/nodes") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }.body<K8sNodeList>()

        nodeList.items.mapNotNull { node ->
            val cpuStr = node.status.capacity["cpu"]
            val memStr = node.status.capacity["memory"]
            if (cpuStr == null || memStr == null) return@mapNotNull null
            val cpuCores = cpuStr.removeSuffix("m").toIntOrNull() ?: return@mapNotNull null
            val memKi = memStr.removeSuffix("Ki").toLongOrNull() ?: return@mapNotNull null
            node.metadata.name to NodeCapacity(cpuCores, memKi * 1024)
        }.toMap()
    } catch (e: Exception) {
        logger.warn("Failed to fetch node capacity from K8s: ${e::class.qualifiedName}: ${e.message}")
        emptyMap()
    } finally {
        client.close()
    }
}

/**
 * 複数シリーズ対応のquery_range。返り値はメトリクスラベル(ここではnode)ごとの時系列。
 */
private suspend fun queryRangeNodeMap(
    client: HttpClient,
    query: String,
    start: Long,
    end: Long,
    step: Int,
    /** 結果のキーに使うメトリクスラベル(既定 "node"、node-exporter系は "kubernetes_pod_name")。 */
    label: String = "node"
): Map<String, List<Pair<Long, Double>>> {
    val url = URLBuilder("$prometheusUrl/api/v1/query_range").apply {
        parameters.append("query", query)
        parameters.append("start", start.toString())
        parameters.append("end", end.toString())
        parameters.append("step", "${step}s")
    }.buildString()

    return try {
        val response = client.get(url).body<PrometheusRangeResponse>()
        if (response.status != "success") {
            logger.warn("Prometheus query_range returned non-success status: $query")
            return emptyMap()
        }
        response.data?.result.orEmpty().mapNotNull { result ->
            val key = result.metric[label] ?: return@mapNotNull null
            val values = result.values.mapNotNull { element ->
                val pair = element.jsonArray
                val timestamp = pair.getOrNull(0)?.jsonPrimitive?.doubleOrNull?.toLong() ?: return@mapNotNull null
                val value = pair.getOrNull(1)?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@mapNotNull null
                timestamp to value
            }
            key to values
        }.toMap()
    } catch (e: Exception) {
        logger.warn("Prometheus query_range failed: ${e::class.qualifiedName}: ${e.message}")
        emptyMap()
    }
}

// ---------------------------------------------------------------------------
// node-exporter(DaemonSet)によるホスト実測
//
// cAdvisor(kubepods配下)と違い、/proc/stat・/proc/meminfo 由来なのでコンテナ外の
// 消費(システムプロセス・カーネル・非K8sのサービス)まで含む。両者は母集団が違うため
// 合算せず、別系列として返す。
//
// 絞り込みは `kubernetes_namespace="node-exporter"` にする。同じDaemonSetを別job
// (job="node-exporter"のServiceMonitor経由)でもスクレイプしており、そちらには
// kubernetes_pod_name / kubernetes_namespace のラベルが無いため、pod名で二重計上されない。
// ---------------------------------------------------------------------------

/** CPU:全コア・全モードのうち実際に動いた時間(iowaitはCPU作業ではないため除外)をコア数で。 */
private const val NODE_HOST_CPU_QUERY =
    """sum by (kubernetes_pod_name) (rate(node_cpu_seconds_total{kubernetes_namespace="node-exporter", mode!~"idle|iowait"}[5m]))"""

/** メモリ: MemTotal - MemAvailable(Linux標準の「使用中」。カッシュは空きに数える)。 */
private const val NODE_HOST_MEM_QUERY =
    """sum by (kubernetes_pod_name) (node_memory_MemTotal_bytes{kubernetes_namespace="node-exporter"} - node_memory_MemAvailable_bytes{kubernetes_namespace="node-exporter"})"""

/** CPU容量 = 各ノードの論理コア数(idleのシリーズはCPUごとに1本)。 */
private const val NODE_HOST_CPU_CAPACITY_QUERY =
    """count by (kubernetes_pod_name) (node_cpu_seconds_total{kubernetes_namespace="node-exporter", mode="idle"})"""

/** メモリ容量(バイト)。 */
private const val NODE_HOST_MEM_CAPACITY_QUERY =
    """max by (kubernetes_pod_name) (node_memory_MemTotal_bytes{kubernetes_namespace="node-exporter"})"""

/** node-exporter のpod名 → K8sノード名(kube-state-metricsのkube_pod_info)。 */
private const val NODE_EXPORTER_POD_TO_NODE_QUERY = """kube_pod_info{namespace="node-exporter"}"""

private const val BYTES_PER_GIB = 1073741824.0

/**
 * pod単位の生系列をノード単位の[K8sNodeUsageDto]へ寄せる(純粋関数・テスト対象)。
 *
 * ポッド名で取得した値は [podToNode] でノード名へ変換する。対応が無いpod(ノードエクスポータが
 * 削除された直後など)は落とし、ノード名に解決できない系列は無視する。
 */
internal fun assembleNodeHostSeries(
    cpuByPod: Map<String, List<Pair<Long, Double>>>,
    memByPod: Map<String, List<Pair<Long, Double>>>,
    cpuCapacityCoresByPod: Map<String, Double>,
    memCapacityBytesByPod: Map<String, Double>,
    podToNode: Map<String, String>
): Map<String, K8sNodeUsageDto> {
    val pods = cpuByPod.keys + memByPod.keys
    return pods.mapNotNull { pod ->
        val node = podToNode[pod] ?: return@mapNotNull null
        val cpuPoints = cpuByPod[pod].orEmpty()
        val memPoints = memByPod[pod].orEmpty().map { (ts, bytes) -> ts to bytes / BYTES_PER_GIB }
        node to K8sNodeUsageDto(
            cpuCores = cpuPoints.map { (ts, v) -> ResourceUsagePointDto(ts, v) },
            memGiB = memPoints.map { (ts, v) -> ResourceUsagePointDto(ts, v) },
            cpuCapacityCores = cpuCapacityCoresByPod[pod]?.toInt(),
            memCapacityGiB = memCapacityBytesByPod[pod]?.let { it / BYTES_PER_GIB }
        )
    }.toMap()
}

/**
 * ノードごとの**ホスト実測**時系列(node-exporter)。cAdvisor由来の [fetchNodeResourceUsageSeries] とは
 * 母集団が違い、こちらはコンテナ外の消費まで含む。取得できない場合は空マップ(呼び出し側は表示を出さない)。
 */
suspend fun fetchNodeHostUsageSeries(rangeMinutes: Int): Map<String, K8sNodeUsageDto> {
    val client = buildPrometheusHttpClient()
    try {
        val endSeconds = System.currentTimeMillis() / 1000
        val startSeconds = endSeconds - rangeMinutes * 60L
        val step = (rangeMinutes * 60 / 120).coerceAtLeast(15)

        val series = coroutineScope {
            val cpuDeferred = async {
                queryRangeNodeMap(client, NODE_HOST_CPU_QUERY, startSeconds, endSeconds, step, POD_NAME_LABEL)
            }
            val memDeferred = async {
                queryRangeNodeMap(client, NODE_HOST_MEM_QUERY, startSeconds, endSeconds, step, POD_NAME_LABEL)
            }
            val cpuCapDeferred = async {
                queryPrometheusVector(client, NODE_HOST_CPU_CAPACITY_QUERY, POD_NAME_LABEL)
            }
            val memCapDeferred = async {
                queryPrometheusVector(client, NODE_HOST_MEM_CAPACITY_QUERY, POD_NAME_LABEL)
            }
            val podToNodeDeferred = async {
                queryPrometheusLabelPairs(client, NODE_EXPORTER_POD_TO_NODE_QUERY, keyLabel = "pod", valueLabel = "node")
            }

            val podToNode = podToNodeDeferred.await()
            if (podToNode.isEmpty()) {
                logger.warn("node-exporter pod->node mapping is empty; node host usage will not be reported")
                return@coroutineScope emptyMap<String, K8sNodeUsageDto>()
            }
            assembleNodeHostSeries(
                cpuByPod = cpuDeferred.await(),
                memByPod = memDeferred.await(),
                cpuCapacityCoresByPod = cpuCapDeferred.await(),
                memCapacityBytesByPod = memCapDeferred.await(),
                podToNode = podToNode
            )
        }
        return series
    } finally {
        client.close()
    }
}

private const val POD_NAME_LABEL = "kubernetes_pod_name"
