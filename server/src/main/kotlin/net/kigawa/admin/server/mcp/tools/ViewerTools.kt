package net.kigawa.admin.server.mcp.tools

import io.ktor.client.HttpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add
import kotlinx.serialization.json.putJsonArray
import net.kigawa.admin.server.AdminRole
import net.kigawa.admin.server.DashboardOverviewDto
import net.kigawa.admin.server.InfrastructureResourceUsageResponse
import net.kigawa.admin.server.InfrastructureTopologyDto
import net.kigawa.admin.server.NetworkTopologyDto
import net.kigawa.admin.server.OrganizationListDto
import net.kigawa.admin.server.ServerStatusListDto
import net.kigawa.admin.server.TrafficResponse
import net.kigawa.admin.server.buildDashboardOverview
import net.kigawa.admin.server.fetchInfrastructureHosts
import net.kigawa.admin.server.fetchInfrastructureResourceUsage
import net.kigawa.admin.server.fetchServerStatuses
import net.kigawa.admin.server.listMyOrganizations
import net.kigawa.admin.server.loadNetworkTopology
import net.kigawa.admin.server.queryTraffic
import net.kigawa.admin.server.mcp.CallToolResult
import net.kigawa.admin.server.mcp.McpServer
import net.kigawa.admin.server.mcp.McpTool
import net.kigawa.admin.server.mcp.ToolContent
import net.kigawa.admin.server.mcp.intValue

/**
 * Do not report fabricated health, metrics, topology, server inventories, or
 * organization membership while viewer tools are not connected to real services.
 * See #225 and #261. No user-provided values are reflected in the response.
 */
internal fun viewerDataUnavailable(toolName: String): CallToolResult =
    CallToolResult(
        content = listOf(ToolContent.Text(
            text = "operation_unavailable: $toolName is not connected to a data service"
        )),
        isError = true,
    )

private val mcpResultJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * REST (`GET /api/servers`) と共有する取得結果を MCP 応答テキスト化する。
 * 構造化 JSON のまま返し、MCP クライアント側で機械的に読めるようにする。
 * 機密値(トークン等)は ServerStatusListDto に含まれない。
 */
internal fun formatServerStatusList(statuses: ServerStatusListDto): String =
    mcpResultJson.encodeToString(ServerStatusListDto.serializer(), statuses)

/**
 * REST (`GET /api/organizations/mine`) と共有する取得結果を MCP 応答テキスト化する。
 * 自分が所属する組織のみで、他ユーザーの情報や秘密値は含まない。
 */
internal fun formatOrganizationList(organizations: OrganizationListDto): String =
    mcpResultJson.encodeToString(OrganizationListDto.serializer(), organizations)

/**
 * REST (`GET /api/network-topology`) と共有する取得結果を MCP 応答テキスト化する。
 * クラスタから収集できない場合は汎用フォールバックの静的トポロジーを返す
 * (REST と同じ動作。捏造ではなく到達不能時の縮退表示)。
 */
internal fun formatNetworkTopology(topology: NetworkTopologyDto): String =
    mcpResultJson.encodeToString(NetworkTopologyDto.serializer(), topology)

/**
 * REST (`GET /api/traffic`) と共有する取得結果を MCP 応答テキスト化する。
 * Prometheus の wg0 送受信レート時系列。引数は範囲分のみで秘密値を含まない。
 */
internal fun formatTraffic(traffic: TrafficResponse): String =
    mcpResultJson.encodeToString(TrafficResponse.serializer(), traffic)

/**
 * REST (`GET /api/infrastructure`) と共有する取得結果を MCP 応答テキスト化する。
 * Proxmox 未設定・到達不能時はフラグ付きの縮退応答になる(REST と同じ)。
 */
internal fun formatInfrastructure(topology: InfrastructureTopologyDto): String =
    mcpResultJson.encodeToString(InfrastructureTopologyDto.serializer(), topology)

/**
 * REST (`GET /api/infrastructure/resource-usage`) と共有する取得結果を
 * MCP 応答テキスト化する。物理ホストとK8sノードの利用量時系列。
 */
internal fun formatResourceUsage(usage: InfrastructureResourceUsageResponse): String =
    mcpResultJson.encodeToString(InfrastructureResourceUsageResponse.serializer(), usage)

/** ダッシュボード概要を MCP 応答テキスト化する。実データの集計のみで秘密値は含まない。 */
internal fun formatDashboardOverview(overview: DashboardOverviewDto): String =
    mcpResultJson.encodeToString(DashboardOverviewDto.serializer(), overview)

/**
 * Registers all MCP tools for viewer role.
 *
 * 読み取り専用 tool のうち、REST と共有できる取得処理があるものは実データに接続する
 * (#225)。外部サービスに依存するものは取得不可時に fail-closed を返す。
 * MCP ハンドラから REST を HTTP で呼び直さず、service 層の関数を直接共有する。
 */
fun McpServer.registerViewerTools(httpClient: HttpClient) {
    registerTool(McpTool(
        name = "dashboard.get",
        description = "Get dashboard overview with key metrics (K8s node and physical host summary via shared services)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
        requiredRole = AdminRole.VIEWER,
        handler = { _, _ ->
            // #225: 既存の共有サービス(k8s ノード状態・物理ホスト一覧)の集計のみを返す。
            // 取得できない場合(k8s API 未接続など)は成功を偽装せず fail-closed。
            val statuses = fetchServerStatuses()
            if (statuses == null) {
                viewerDataUnavailable("dashboard.get")
            } else {
                val infrastructure = fetchInfrastructureHosts()
                val overview = buildDashboardOverview(
                    statuses = statuses,
                    infrastructure = infrastructure,
                    nowEpochSeconds = System.currentTimeMillis() / 1000
                )
                CallToolResult(
                    content = listOf(ToolContent.Text(formatDashboardOverview(overview))),
                    isError = false
                )
            }
        }
    ))

    registerTool(McpTool(
        name = "dashboard.getTraffic",
        description = "Get network traffic data (wg0 receive/transmit bitrate via shared queryTraffic service)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("rangeMinutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "Time range in minutes")
                    put("default", 60)
                })
            })
        },
        requiredRole = AdminRole.VIEWER,
        handler = { context, args ->
            // #225: REST GET /api/traffic と同じ取得処理・範囲制限を共有する。
            val rangeMinutes = args?.get("rangeMinutes")?.intValue?.coerceIn(5, 1440) ?: 60
            CallToolResult(
                content = listOf(ToolContent.Text(
                    formatTraffic(queryTraffic(httpClient, rangeMinutes))
                )),
                isError = false
            )
        }
    ))

    registerTool(McpTool(
        name = "network.topology.get",
        description = "Get network topology graph (Kubernetes nodes via shared loadNetworkTopology service; generic fallback when cluster is unreachable)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
        requiredRole = AdminRole.VIEWER,
        handler = { context, _ ->
            // #225: REST GET /api/network-topology と同じ取得処理・組織スコープを共有する。
            // 管理者は全ノード、それ以外は自分の所属組織のノードのみ。
            val allowedOrgIds = if (context.principal.roles.contains(AdminRole.ADMIN)) {
                null
            } else {
                listMyOrganizations(httpClient, context.principal.userId)
                    ?.organizations?.map { it.id }?.toSet() ?: emptySet()
            }
            CallToolResult(
                content = listOf(ToolContent.Text(
                    formatNetworkTopology(loadNetworkTopology(httpClient, allowedOrgIds))
                )),
                isError = false
            )
        }
    ))

    registerTool(McpTool(
        name = "servers.list",
        description = "List all servers with their status (Kubernetes nodes via shared fetchServerStatuses service)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
        requiredRole = AdminRole.VIEWER,
        handler = { _, _ ->
            // #225: REST GET /api/servers と同じ取得処理を共有する。
            // クラスタ外・RBAC未反映などで取得できない場合は成功を偽装せず
            // fail-closed (operation_unavailable) を返す。
            val statuses = fetchServerStatuses()
            if (statuses == null) {
                viewerDataUnavailable("servers.list")
            } else {
                CallToolResult(
                    content = listOf(ToolContent.Text(formatServerStatusList(statuses))),
                    isError = false
                )
            }
        }
    ))

    registerTool(McpTool(
        name = "infrastructure.get",
        description = "Get infrastructure overview (Proxmox hosts via shared fetchInfrastructureHosts service)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
        requiredRole = AdminRole.VIEWER,
        handler = { _, _ ->
            // #225: REST GET /api/infrastructure と同じ取得処理を共有する。
            CallToolResult(
                content = listOf(ToolContent.Text(
                    formatInfrastructure(fetchInfrastructureHosts())
                )),
                isError = false
            )
        }
    ))

    registerTool(McpTool(
        name = "infrastructure.resourceUsage.get",
        description = "Get infrastructure resource usage metrics (physical hosts and K8s nodes via shared fetchInfrastructureResourceUsage service)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("rangeMinutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "Time range in minutes")
                    put("default", 60)
                })
            })
        },
        requiredRole = AdminRole.VIEWER,
        handler = { context, args ->
            // #225: REST GET /api/infrastructure/resource-usage と同じ取得処理・
            // 範囲制限を共有する。
            val rangeMinutes = args?.get("rangeMinutes")?.intValue?.coerceIn(15, 1440) ?: 60
            CallToolResult(
                content = listOf(ToolContent.Text(
                    formatResourceUsage(fetchInfrastructureResourceUsage(rangeMinutes))
                )),
                isError = false
            )
        }
    ))

    registerTool(McpTool(
        name = "organizations.mine",
        description = "Get organizations accessible to current user (via shared listMyOrganizations service)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
        requiredRole = AdminRole.VIEWER,
        handler = { context, _ ->
            // #225: REST GET /api/organizations/mine と同じ取得処理を共有する。
            // sub は JWT の sub クレーム由来(userinfo への依存なし。issue #183)。
            // 取得できない場合は成功を偽装せず fail-closed を返す。
            val organizations = listMyOrganizations(httpClient, context.principal.userId)
            if (organizations == null) {
                viewerDataUnavailable("organizations.mine")
            } else {
                CallToolResult(
                    content = listOf(ToolContent.Text(formatOrganizationList(organizations))),
                    isError = false
                )
            }
        }
    ))
}