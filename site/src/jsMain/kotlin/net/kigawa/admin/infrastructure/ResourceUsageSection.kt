package net.kigawa.admin.infrastructure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.varabyte.kobweb.compose.css.Cursor
import com.varabyte.kobweb.compose.css.FontSize
import com.varabyte.kobweb.compose.css.FontWeight
import com.varabyte.kobweb.compose.foundation.layout.Arrangement
import com.varabyte.kobweb.compose.foundation.layout.Column
import com.varabyte.kobweb.compose.foundation.layout.Row
import com.varabyte.kobweb.compose.ui.Alignment
import com.varabyte.kobweb.compose.ui.Modifier
import com.varabyte.kobweb.compose.ui.graphics.Colors
import com.varabyte.kobweb.compose.ui.modifiers.*
import com.varabyte.kobweb.silk.components.text.SpanText
import io.ktor.client.HttpClient
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.web.css.Color
import org.jetbrains.compose.web.css.height
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.css.rgba
import org.jetbrains.compose.web.css.style
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Canvas
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLCanvasElement
import kotlin.math.PI
import kotlin.math.round

private val RANGE_OPTIONS = listOf(
    60 to "1時間",
    360 to "6時間",
    1440 to "24時間"
)

private const val CPU_COLOR = "#2A78D6"
private const val MEMORY_COLOR = "#008300"

/** 期間選択肢のラベル(issue #168でノードカード側からも使う)。 */
private fun rangeLabel(rangeMinutes: Int): String =
    RANGE_OPTIONS.firstOrNull { it.first == rangeMinutes }?.second ?: "${rangeMinutes}分"

/**
 * ノードカードへ渡す、ノード別リソースグラフの表示状態(issue #168)。
 * レスポンスには全ノード分が同時に含まれるため、取得はページ側で1回だけ行い、
 * ノード数分のAPI呼び出しは増やさない。seriesがnullのときはグラフを出さない。
 *
 * @param nodeName グラフのcanvas idに含めるノード名(複数カード展開時のid衝突回避)
 */
data class NodeUsageUiState(
    val nodeName: String,
    val series: K8sNodeUsageSeries?,
    val rangeMinutes: Int,
    val loading: Boolean,
    val error: String?
)

/**
 * インフラのリソース利用量グラフ(issue #132)。
 * 上部にサーバー全体のサマリー(物理ホスト全体・K8sノード全体の合算)を置き、その下に
 * 物理ホスト(Proxmox rrddata)ごとのCPU/メモリを、時間範囲セレクタ(1時間/6時間/24時間)付きで
 * 表示する。K8sノードごとのグラフはノードの詳細カードへ移設した(issue #168)ため、
 * ノード分は[NodeResourceUsageCharts]が各ノードカード内で描画する。
 *
 * レスポンスに物理ホスト分・ノード分・全体集計が同時に含まれるため、取得はページ側で
 * 1回だけ行い、ここでは描画と期間選択の受け持ちだけを行う。
 *
 * @param data ページ側で取得したレスポンス。取得前・取得失敗時はnull。
 * @param onRangeChange 期間選択の変更をページ側の取得状態へ伝える。
 */
@Composable
fun ResourceUsageSection(
    rangeMinutes: Int,
    onRangeChange: (Int) -> Unit,
    data: ResourceUsageResponse?,
    loading: Boolean,
    error: String?
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.px)
            .backgroundColor(Colors.White)
            .borderRadius(8.px)
            .boxShadow(offsetX = 0.px, offsetY = 2.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.08)),
        verticalArrangement = Arrangement.spacedBy(12.px)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SpanText("サーバー全体のリソース使用状況", modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Medium))
            Row(horizontalArrangement = Arrangement.spacedBy(8.px)) {
                RANGE_OPTIONS.forEach { (minutes, label) ->
                    val active = rangeMinutes == minutes
                    SpanText(
                        label,
                        modifier = Modifier
                            .padding(leftRight = 10.px, topBottom = 6.px)
                            .onClick { onRangeChange(minutes) }
                            .cursor(if (active) Cursor.Default else Cursor.Pointer)
                            .borderRadius(6.px)
                            .let { if (active) it.backgroundColor(rgba(42, 120, 214, 0.15)) else it }
                            .color(if (active) Color("#2A78D6") else Colors.Gray)
                            .fontWeight(if (active) FontWeight.Bold else FontWeight.Normal)
                            .fontSize(FontSize.Small)
                    )
                }
            }
        }

        when {
            loading -> SpanText(
                "リソース使用量を読み込み中...",
                modifier = Modifier.color(Colors.Gray).fontSize(FontSize.Small)
            )
            error != null -> SpanText(
                "リソース使用量を取得できませんでした: $error",
                modifier = Modifier.color(Colors.Red).fontSize(FontSize.Small)
            )
            data != null -> {
                val response = data!!
                // 全体サマリー(層ごとの合算)。詳細な内訳と同一レスポンスで届くため追加取得しない。
                FleetTotalsBlock(response = response, rangeMinutes = rangeMinutes)
                if (response.physicalHosts.isNotEmpty()) {
                    SpanText(
                        "物理ホスト別の内訳",
                        modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Small).padding(top = 4.px)
                    )
                    response.physicalHosts.entries.sortedBy { it.key }.forEach { (hostName, series) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.px)
                        ) {
                            UsageChartCard(
                                title = "$hostName · CPU",
                                points = series.cpuPercent,
                                fixedMax = 100.0,
                                color = CPU_COLOR,
                                canvasId = "usage-cpu-$hostName-$rangeMinutes",
                                formatValue = { v -> "${round(v * 10) / 10}%" },
                                // 0〜100%のグラフの母数は常に全コア(=100%)。ラベルにコア数を添える(#167)。
                                capacityValue = 100.0,
                                capacityLabel = series.maxCpuCores?.let { "容量 $it コア" },
                                valueInPercent = true
                            )
                            UsageChartCard(
                                title = "$hostName · メモリ",
                                points = series.memGiB,
                                fixedMax = series.maxMemGiB,
                                color = MEMORY_COLOR,
                                canvasId = "usage-mem-$hostName-$rangeMinutes",
                                formatValue = { v -> "${round(v * 10) / 10} GiB" },
                                capacityValue = series.maxMemGiB,
                                capacityLabel = series.maxMemGiB?.let { "容量 ${round(it * 10) / 10} GiB" }
                            )
                        }
                    }
                } else {
                    SpanText(
                        "物理ホストのリソース使用量データがありません",
                        modifier = Modifier.color(Colors.Gray).fontSize(FontSize.Small)
                    )
                }
            }
        }
    }
}

/**
 * サーバー全体のリソース使用状況(測定元ごとの合算)。
 *
 * 3つの行は**別々の測定**で、母集団が違うため合算しない:
 *  - 物理ホスト(Proxmox): ハイパーバイザの実消費。自機のVMを含む。
 *  - K8sノード(実機): node-exporter の /proc/stat 由来。コンテナ外の消費まで含む。
 *  - K8sノード(コンテナ): cAdvisor の kubepods 配下のみ。OS・システムプロセス分を含まない。
 *
 * 物理ホスト行とK8sノード行はVMで重複する。逆に、スタンドアロン物理ノードは
 * K8sノード(実機)行に入っており、ハードウェアの姿はこの3行で揃う。
 */
@Composable
private fun FleetTotalsBlock(response: ResourceUsageResponse, rangeMinutes: Int) {
    val physical = response.totals.physicalHosts
    val containers = response.totals.k8sNodes
    val hostMeasured = aggregateNodeSeries(response.nodeHosts)
    if (physical == null && containers == null && hostMeasured == null) {
        SpanText(
            "サーバー全体の集計データがありません",
            modifier = Modifier.color(Colors.Gray).fontSize(FontSize.Small)
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.px)) {
        physical?.let { series ->
            FleetLayerCard(
                title = "物理ホスト全体(Proxmox)",
                memberLabel = "${series.memberCount}台",
                note = "ハイパーバイザの実消費(自機のVMを含む)",
                cpuPoints = series.cpuCores,
                cpuCapacity = series.cpuCapacityCores,
                memPoints = series.memGiB,
                memCapacity = series.memCapacityGiB,
                keyPrefix = "fleet-phys",
                rangeMinutes = rangeMinutes
            )
        }
        hostMeasured?.let { series ->
            FleetLayerCard(
                title = "K8sノード全体(実機)",
                memberLabel = "${series.memberCount}ノード",
                note = "node-exporterによるホスト実測(iowait除く)",
                cpuPoints = series.cpuCores,
                cpuCapacity = series.cpuCapacityCores,
                memPoints = series.memGiB,
                memCapacity = series.memCapacityGiB,
                keyPrefix = "fleet-nodehost",
                rangeMinutes = rangeMinutes
            )
        }
        containers?.let { series ->
            FleetLayerCard(
                title = "K8sノード全体(コンテナ)",
                memberLabel = "${series.memberCount}ノード",
                note = "cAdvisorによるPod消費(OS分を含まない)",
                cpuPoints = series.cpuCores,
                cpuCapacity = series.cpuCapacityCores,
                memPoints = series.memGiB,
                memCapacity = series.memCapacityGiB,
                keyPrefix = "fleet-k8s",
                rangeMinutes = rangeMinutes
            )
        }
        SpanText(
            "※ 各行は測定元が違うため合算できません。物理ホスト行は自機のVMを含みK8sノード行と重複します" +
                "(スタンドアロン物理ノードはK8sノードの実機行に入ります)。",
            modifier = Modifier.color(Colors.Gray).fontSize(FontSize.Small)
        )
        SpanText(
            "※ 「実機」はホスト全体(/proc/stat)、「コンテナ」はPodのみです。両者の差はコンテナ外の消費です。",
            modifier = Modifier.color(Colors.Gray).fontSize(FontSize.Small)
        )
    }
}

/** 層(物理ホスト全体 / K8sノード全体)1つ分のカード。CPU・メモリの2本のグラフを持つ。 */
@Composable
private fun FleetLayerCard(
    title: String,
    memberLabel: String,
    note: String,
    cpuPoints: List<ResourceUsagePoint>,
    cpuCapacity: Double?,
    memPoints: List<ResourceUsagePoint>,
    memCapacity: Double?,
    keyPrefix: String,
    rangeMinutes: Int
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.px)
            .backgroundColor(rgba(0, 0, 0, 0.03))
            .borderRadius(8.px),
        verticalArrangement = Arrangement.spacedBy(8.px)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.px),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SpanText(title, modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Medium))
                SpanText(memberLabel, modifier = Modifier.fontSize(FontSize.Small).color(Colors.Gray))
            }
            SpanText(note, modifier = Modifier.fontSize(FontSize.Small).color(Colors.Gray))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.px)
        ) {
            UsageChartCard(
                title = "CPU",
                points = cpuPoints,
                fixedMax = cpuCapacity,
                color = CPU_COLOR,
                canvasId = "$keyPrefix-cpu-$rangeMinutes",
                formatValue = { v -> "${round(v * 100) / 100}コア" },
                capacityValue = cpuCapacity,
                capacityLabel = cpuCapacity?.let { "容量 ${round(it * 100) / 100}コア" }
            )
            UsageChartCard(
                title = "メモリ",
                points = memPoints,
                fixedMax = memCapacity,
                color = MEMORY_COLOR,
                canvasId = "$keyPrefix-mem-$rangeMinutes",
                formatValue = { v -> "${round(v * 10) / 10} GiB" },
                capacityValue = memCapacity,
                capacityLabel = memCapacity?.let { "容量 ${round(it * 10) / 10} GiB" }
            )
        }
    }
}

/**
 * ノードカード内に表示するノード別CPU/メモリ時系列(issue #168)。
 * ページ上部に並んでいたノード個別のグラフを、ノードの状態・ハードウェア情報と
 * 一か所で確認できるようにするためServerCardから使う。期間はページ上部のセレクタと
 * 連動させ、取得をノード数分増やさない。
 *
 * Canvas描画は呼び出し側(ノードカード)が展開したときだけ行われる。
 */
@Composable
fun NodeResourceUsageCharts(usage: NodeUsageUiState) {
    val series = usage.series
    val loadError = usage.error
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.px),
        verticalArrangement = Arrangement.spacedBy(6.px)
    ) {
        SpanText(
            "リソース推移 (${rangeLabel(usage.rangeMinutes)})",
            modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Small)
        )
        when {
            usage.loading -> SpanText(
                "リソース使用量を読み込み中...",
                modifier = Modifier.color(Colors.Gray).fontSize(FontSize.Small)
            )
            loadError != null -> SpanText(
                "リソース使用量を取得できませんでした: $loadError",
                modifier = Modifier.color(Colors.Red).fontSize(FontSize.Small)
            )
            series == null -> SpanText(
                "リソース使用量データがありません",
                modifier = Modifier.color(Colors.Gray).fontSize(FontSize.Small)
            )
            else -> Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.px)
            ) {
                UsageChartCard(
                    title = "CPU",
                    points = series.cpuCores,
                    fixedMax = series.cpuCapacityCores?.toDouble(),
                    color = CPU_COLOR,
                    // ノード名と期間を含めて、複数カードを展開したときのid衝突を避ける。
                    canvasId = "usage-kcpu-${usage.nodeName}-${usage.rangeMinutes}",
                    formatValue = { v -> "${round(v * 100) / 100}コア" },
                    capacityValue = series.cpuCapacityCores?.toDouble(),
                    capacityLabel = series.cpuCapacityCores?.let { "容量 $it コア" }
                )
                UsageChartCard(
                    title = "メモリ",
                    points = series.memGiB,
                    fixedMax = series.memCapacityGiB,
                    color = MEMORY_COLOR,
                    canvasId = "usage-kmem-${usage.nodeName}-${usage.rangeMinutes}",
                    formatValue = { v -> "${round(v * 10) / 10} GiB" },
                    capacityValue = series.memCapacityGiB,
                    capacityLabel = series.memCapacityGiB?.let { "容量 ${round(it * 10) / 10} GiB" }
                )
            }
        }
    }
}

/**
 * 1メトリック分のチャートカード(タイトル+現在値/母数ラベル+折れ線)。
 * 母数(割合の分母)は実測最大ではなくハードウェア容量を使う(#167)。
 * 容量が得られない場合のみ従来通りの実測最大にフォールバックして表示を崩さない。
 *
 * @param capacityValue 容量。ポイントと同じ単位で渡すこと(GiB対GiB、コア対コア)。
 * @param capacityLabel 母数として表示するラベル(例: "容量 8 コア")
 * @param valueInPercent ポイントが既に0〜100%の値かどうか(物理ホストCPU)
 */
@Composable
private fun UsageChartCard(
    title: String,
    points: List<ResourceUsagePoint>,
    fixedMax: Double?,
    color: String,
    canvasId: String,
    formatValue: (Double) -> String,
    capacityValue: Double? = null,
    capacityLabel: String? = null,
    valueInPercent: Boolean = false
) {
    Column(
        modifier = Modifier
            .width(50.percent)
            .padding(8.px)
            .backgroundColor(rgba(0, 0, 0, 0.03))
            .borderRadius(6.px),
        verticalArrangement = Arrangement.spacedBy(4.px)
    ) {
        val max = points.maxOfOrNull { it.value }
        val current = points.lastOrNull()?.value
        // 母数は容量を優先し、容量不明のときだけ従来通りの実測最大を使う(#167)。
        val summary = when {
            current == null -> "データなし"
            // 0〜100%のグラフは元々容量(全コア)が分母なので、%を重ねず容量だけ添える。
            valueInPercent && capacityLabel != null -> "現在 ${formatValue(current)} ($capacityLabel)"
            valueInPercent -> "現在 ${formatValue(current)} (母数 100%)"
            capacityValue != null && capacityValue > 0 -> {
                val percent = round(current / capacityValue * 100).toInt()
                "現在 ${formatValue(current)} / ${capacityLabel ?: formatValue(capacityValue)} (${percent}%)"
            }
            else -> "現在 ${formatValue(current)}" +
                (max?.let { " / 最大 ${formatValue(it)}" } ?: "")
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SpanText(title, modifier = Modifier.fontSize(FontSize.Small).fontWeight(FontWeight.Bold))
            SpanText(
                summary,
                modifier = Modifier.fontSize(FontSize.Small).color(Colors.Gray)
            )
        }
        UsageLineChart(
            canvasId = canvasId,
            points = points,
            color = color,
            fixedMax = fixedMax,
            chartHeight = 72,
            // Y軸上限(=母数)が容量のときは、その旨がグラフ上でも分かるように軸ラベルを出す(#167)。
            // 容量不明で自動スケールしている場合は出さない。
            axisTopLabel = capacityLabel ?: if (valueInPercent) "母数 100%" else null
        )
    }
}

/**
 * Canvas 2Dによるシンプルな折れ線グラフ。NetworkMapCanvasと同じ描画方式(Canvas +
 * CanvasRenderingContext2D)を使い、外部ライブラリに依存しない。
 * グリッド線(25/50/75%)・線の下の薄い塗り・現在値のドットを描画する。
 *
 * @param axisTopLabel Y軸上限(母数)のラベル。容量を示す文字列を左上に描く(#167)。
 */
@Composable
private fun UsageLineChart(
    canvasId: String,
    points: List<ResourceUsagePoint>,
    color: String,
    fixedMax: Double?,
    chartHeight: Int,
    axisTopLabel: String? = null
) {
    Canvas(attrs = {
        id(canvasId)
        style {
            width(100.percent)
            height(chartHeight.px)
        }
    })

    LaunchedEffect(points, canvasId, fixedMax, chartHeight, axisTopLabel) {
        val canvas = document.getElementById(canvasId) as? HTMLCanvasElement ?: return@LaunchedEffect
        val dpr = window.devicePixelRatio.coerceAtLeast(1.0)
        val cssWidth = canvas.clientWidth.coerceAtLeast(10)
        val cssHeight = chartHeight
        canvas.width = (cssWidth * dpr).toInt()
        canvas.height = (cssHeight * dpr).toInt()
        val ctx = canvas.getContext("2d") as? CanvasRenderingContext2D ?: return@LaunchedEffect
        ctx.scale(dpr, dpr)
        ctx.clearRect(0.0, 0.0, cssWidth.toDouble(), cssHeight.toDouble())

        if (points.isEmpty()) {
            ctx.fillStyle = "#9CA3AF"
            ctx.font = "12px sans-serif"
            // 既定のtextAlign/textBaselineで中央寄せするため、文字幅を測って描画開始位置をずらす。
            val text = "データなし"
            val textWidth = ctx.measureText(text).width
            ctx.fillText(text, (cssWidth - textWidth) / 2.0, cssHeight / 2.0)
            return@LaunchedEffect
        }

        val padLeft = 6.0
        val padRight = 6.0
        val padTop = 6.0
        val padBottom = 6.0
        val plotW = cssWidth - padLeft - padRight
        val plotH = cssHeight - padTop - padBottom
        val values = points.map { it.value }
        val maxY = fixedMax ?: ((values.maxOrNull() ?: 0.0) * 1.1).coerceAtLeast(0.001)
        val minY = if (fixedMax != null) 0.0 else ((values.minOrNull() ?: 0.0) * 0.9).coerceAtLeast(0.0)
        val range = (maxY - minY).coerceAtLeast(0.0001)

        fun xAt(index: Int): Double =
            if (points.size <= 1) padLeft + plotW / 2.0
            else padLeft + plotW * index / (points.size - 1.0)

        fun yAt(v: Double): Double = padTop + plotH * (1.0 - (v - minY) / range)

        // グリッド線(25/50/75%)
        ctx.strokeStyle = "#E5E7EB"
        ctx.lineWidth = 1.0
        for (f in listOf(0.25, 0.5, 0.75)) {
            val y = padTop + plotH * f
            ctx.beginPath()
            ctx.moveTo(padLeft, y)
            ctx.lineTo(cssWidth - padRight, y)
            ctx.stroke()
        }

        // 線の下を薄く塗る
        ctx.globalAlpha = 0.12
        ctx.fillStyle = color
        ctx.beginPath()
        ctx.moveTo(xAt(0), yAt(points[0].value))
        for (i in 1 until points.size) {
            ctx.lineTo(xAt(i), yAt(points[i].value))
        }
        ctx.lineTo(xAt(points.size - 1), cssHeight - padBottom)
        ctx.lineTo(xAt(0), cssHeight - padBottom)
        ctx.closePath()
        ctx.fill()
        ctx.globalAlpha = 1.0

        // 折れ線
        ctx.strokeStyle = color
        ctx.lineWidth = 2.0
        // 既定のlineJoin/lineCap(round相当)で折れ線を描く。textAlign等はDOM型がenumのため
        // 設定せず、必要なら文字幅を測って位置調整する方式にしている。
        ctx.beginPath()
        for (i in points.indices) {
            val x = xAt(i)
            val y = yAt(points[i].value)
            if (i == 0) ctx.moveTo(x, y) else ctx.lineTo(x, y)
        }
        ctx.stroke()

        // 最後の点(現在値)を強調
        val last = points.last()
        ctx.fillStyle = color
        ctx.beginPath()
        ctx.arc(xAt(points.size - 1), yAt(last.value), 3.0, 0.0, PI * 2.0)
        ctx.fill()

        // Y軸上限(母数=ハードウェア容量)のラベルを左上に描く(#167)。折れ線より後ろだと
        // 見えなくなるため最後に描き、既定のtextAlign(左寄せ)・textBaseline(下端)のままで
        // 文字幅を触らずに配置している。
        val topLabel = axisTopLabel
        if (topLabel != null) {
            ctx.font = "10px sans-serif"
            ctx.fillStyle = "#6B7280"
            ctx.fillText(topLabel, padLeft, padTop + 8.0)
        }
    }
}

/**
 * グルーピングされたリソース使用量グラフ(issue #147)。
 * role / pciType / physicalHost の3軸でタブ切り替え表示。
 *
 * @param onLoadState 読み込み状態を親ページの全体進捗へ伝える(issue #166)。
 */
@Composable
fun GroupedResourceUsageSection(
    httpClient: HttpClient,
    accessToken: String,
    onLoadState: (SectionLoadState) -> Unit = {}
) {
    var rangeMinutes by remember { mutableStateOf(60) }
    var data by remember { mutableStateOf<GroupedResourceUsageResponse?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var activeTab by remember { mutableStateOf(0) }  // 0: role, 1: pciType, 2: physicalHost

    val TABS = listOf("役割別" to "byRole", "PCIe別" to "byPciType", "物理ホスト別" to "byPhysicalHost")

    LaunchedEffect(rangeMinutes) {
        loading = true
        error = null
        // 初回の読み込みだけ全体進捗に出す(ResourceUsageSectionと同じ理由、issue #166)。
        val reportProgress = data == null
        if (reportProgress) onLoadState(SectionLoadState.Loading)
        try {
            data = fetchGroupedResourceUsage(httpClient, accessToken, rangeMinutes)
            if (reportProgress) onLoadState(SectionLoadState.Loaded)
        } catch (e: CancellationException) {
            // レンジ変更・アンマウントによるキャンセルは失敗ではない(次の取得側が記録する)
        } catch (e: Throwable) {
            error = e.message ?: "取得に失敗しました"
            data = null
            if (reportProgress) onLoadState(SectionLoadState.Failed)
        }
        loading = false
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.px)
            .backgroundColor(Colors.White)
            .borderRadius(8.px)
            .boxShadow(offsetX = 0.px, offsetY = 2.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.08)),
        verticalArrangement = Arrangement.spacedBy(12.px)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SpanText("ノードグループ別リソース使用量", modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Medium))
            Row(horizontalArrangement = Arrangement.spacedBy(4.px)) {
                RANGE_OPTIONS.forEach { (minutes, label) ->
                    val active = rangeMinutes == minutes
                    SpanText(
                        label,
                        modifier = Modifier
                            .padding(leftRight = 10.px, topBottom = 6.px)
                            .onClick { rangeMinutes = minutes }
                            .cursor(if (active) Cursor.Default else Cursor.Pointer)
                            .borderRadius(6.px)
                            .let { if (active) it.backgroundColor(rgba(42, 120, 214, 0.15)) else it }
                            .color(if (active) Color("#2A78D6") else Colors.Gray)
                            .fontWeight(if (active) FontWeight.Bold else FontWeight.Normal)
                            .fontSize(FontSize.Small)
                    )
                }
            }
        }

        // タブ選択
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.px),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TABS.forEachIndexed { index, (label, _) ->
                val active = activeTab == index
                SpanText(
                    label,
                    modifier = Modifier
                        .padding(leftRight = 16.px, topBottom = 8.px)
                        .onClick { activeTab = index }
                        .cursor(if (active) Cursor.Default else Cursor.Pointer)
                        .borderRadius(6.px)
                        .let { if (active) it.backgroundColor(rgba(42, 120, 214, 0.15)) else it }
                        .color(if (active) Color("#2A78D6") else Colors.Gray)
                        .fontWeight(if (active) FontWeight.Bold else FontWeight.Normal)
                        .fontSize(FontSize.Small)
                )
            }
        }

        when {
            loading -> SpanText(
                "グループ別メトリクスを読み込み中...",
                modifier = Modifier.color(Colors.Gray).fontSize(FontSize.Small)
            )
            error != null -> SpanText(
                "取得に失敗しました: $error",
                modifier = Modifier.color(Colors.Red).fontSize(FontSize.Small)
            )
            data != null -> {
                val groups = when (activeTab) {
                    0 -> data!!.byRole
                    1 -> data!!.byPciType
                    2 -> data!!.byPhysicalHost
                    else -> emptyMap()
                }
                if (groups.isEmpty()) {
                    SpanText("表示するデータがありません", modifier = Modifier.color(Colors.Gray).fontSize(FontSize.Small))
                } else {
                    groups.entries.sortedBy { it.key }.forEach { (groupName, series) ->
                        GroupedSeriesCard(
                            groupName = groupName,
                            series = series,
                            groupCount = series.nodeCount
                        )
                    }
                }
            }
        }
    }
}

/** グループ単位のカード(CPU/メモリ2本のグラフ + ノード数表示) */
@Composable
private fun GroupedSeriesCard(
    groupName: String,
    series: GroupedSeries,
    groupCount: Int
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.px)
            .backgroundColor(rgba(0, 0, 0, 0.03))
            .borderRadius(8.px),
        verticalArrangement = Arrangement.spacedBy(8.px)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SpanText(groupName, modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Medium))
            SpanText(
                "$groupCount ノード",
                modifier = Modifier.fontSize(FontSize.Small).color(Colors.Gray)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.px)
        ) {
            UsageChartCard(
                title = "CPU",
                points = series.cpuCores,
                fixedMax = series.cpuCapacityCores,
                color = CPU_COLOR,
                canvasId = "grouped-cpu-${groupName}-${kotlin.random.Random.nextLong()}",
                formatValue = { v -> "${kotlin.math.round(v * 100) / 100}コア" },
                capacityValue = series.cpuCapacityCores,
                capacityLabel = series.cpuCapacityCores?.let { "容量 ${kotlin.math.round(it * 100) / 100}コア" }
            )
            UsageChartCard(
                title = "メモリ",
                points = series.memGiB,
                fixedMax = series.memCapacityGiB,
                color = MEMORY_COLOR,
                canvasId = "grouped-mem-${groupName}-${kotlin.random.Random.nextLong()}",
                formatValue = { v -> "${kotlin.math.round(v * 10) / 10} GiB" },
                capacityValue = series.memCapacityGiB,
                capacityLabel = series.memCapacityGiB?.let { "容量 ${kotlin.math.round(it * 10) / 10} GiB" }
            )
        }
    }
}