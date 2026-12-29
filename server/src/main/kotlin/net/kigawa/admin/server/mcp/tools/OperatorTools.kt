package net.kigawa.admin.server.mcp.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add
import kotlinx.serialization.json.putJsonArray
import net.kigawa.admin.server.ActionResultDto
import net.kigawa.admin.server.AdminRole
import net.kigawa.admin.server.DrainResultDto
import net.kigawa.admin.server.deletePod
import net.kigawa.admin.server.drainNode
import net.kigawa.admin.server.gracefulNodeShutdown
import net.kigawa.admin.server.setNodeSchedulable
import net.kigawa.admin.server.mcp.CallToolResult
import net.kigawa.admin.server.mcp.McpServer
import net.kigawa.admin.server.mcp.McpTool
import net.kigawa.admin.server.mcp.ToolContent
import net.kigawa.admin.server.mcp.intValue
import net.kigawa.admin.server.mcp.stringValue
import net.kigawa.admin.server.mcp.boolValue

/**
 * operator tool (#225)。REST (`/api/servers/...`) と同じ service 層の関数を共有し、
 * 実 operation の結果をそのまま返す。成功を偽装しない(client 側で isError と結果を確認できる)。
 */
private val operatorJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal fun operatorActionResult(result: ActionResultDto): CallToolResult {
    val text = operatorJson.encodeToString(ActionResultDto.serializer(), result)
    return CallToolResult(
        content = listOf(ToolContent.Text(text)),
        isError = !result.success
    )
}

internal fun operatorDrainResult(result: DrainResultDto): CallToolResult {
    val text = operatorJson.encodeToString(DrainResultDto.serializer(), result)
    return CallToolResult(
        content = listOf(ToolContent.Text(text)),
        isError = result.failed > 0
    )
}

private fun requiredArgumentError(name: String) = CallToolResult(
    content = listOf(ToolContent.Text("$name is required")),
    isError = true
)

private fun confirmRequired(action: String) = CallToolResult(
    content = listOf(ToolContent.Text("$action not confirmed. Set confirm=true to proceed.")),
    isError = true
)

/**
 * Registers all MCP tools for operator role
 */
fun McpServer.registerOperatorTools() {
    registerTool(McpTool(
        name = "servers.cordon",
        description = "Cordon a Kubernetes node (mark as unschedulable) via shared setNodeSchedulable service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("nodeName", buildJsonObject {
                    put("type", "string")
                    put("description", "Name of the node to cordon")
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Set to true to confirm this destructive operation")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("nodeName"))
            }
        },
        requiredRole = AdminRole.OPERATOR,
        handler = { _, args ->
            val nodeName = args?.get("nodeName")?.stringValue?.trim() ?: ""
            val confirm = args?.get("confirm")?.boolValue ?: false
            when {
                !confirm -> confirmRequired("Cordon")
                nodeName.isBlank() -> requiredArgumentError("nodeName")
                else -> operatorActionResult(setNodeSchedulable(nodeName, schedulable = false))
            }
        }
    ))

    registerTool(McpTool(
        name = "servers.uncordon",
        description = "Uncordon a Kubernetes node (mark as schedulable) via shared setNodeSchedulable service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("nodeName", buildJsonObject {
                    put("type", "string")
                    put("description", "Name of the node to uncordon")
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Set to true to confirm this operation")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("nodeName"))
            }
        },
        requiredRole = AdminRole.OPERATOR,
        handler = { _, args ->
            val nodeName = args?.get("nodeName")?.stringValue?.trim() ?: ""
            val confirm = args?.get("confirm")?.boolValue ?: false
            when {
                !confirm -> confirmRequired("Uncordon")
                nodeName.isBlank() -> requiredArgumentError("nodeName")
                else -> operatorActionResult(setNodeSchedulable(nodeName, schedulable = true))
            }
        }
    ))

    registerTool(McpTool(
        name = "servers.drain",
        description = "Drain a Kubernetes node (evict all non-DaemonSet pods) via shared drainNode service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("nodeName", buildJsonObject {
                    put("type", "string")
                    put("description", "Name of the node to drain")
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Set to true to confirm this destructive operation")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("nodeName"))
            }
        },
        requiredRole = AdminRole.OPERATOR,
        handler = { _, args ->
            val nodeName = args?.get("nodeName")?.stringValue?.trim() ?: ""
            val confirm = args?.get("confirm")?.boolValue ?: false
            when {
                !confirm -> confirmRequired("Drain")
                nodeName.isBlank() -> requiredArgumentError("nodeName")
                else -> operatorDrainResult(drainNode(nodeName))
            }
        }
    ))

    registerTool(McpTool(
        name = "servers.reboot",
        description = "Reboot a server gracefully (cordon/drain then SSH reboot) via shared gracefulNodeShutdown service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("serverName", buildJsonObject {
                    put("type", "string")
                    put("description", "Name of the node to reboot")
                })
                put("drainTimeoutSeconds", buildJsonObject {
                    put("type", "integer")
                    put("description", "Seconds to wait for drain completion (0-1800)")
                    put("default", 60)
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Set to true to confirm this destructive operation")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("serverName"))
            }
        },
        requiredRole = AdminRole.OPERATOR,
        handler = { _, args ->
            val serverName = args?.get("serverName")?.stringValue?.trim() ?: ""
            val drainTimeout = (args?.get("drainTimeoutSeconds")?.intValue ?: 60).coerceIn(0, 1800)
            val confirm = args?.get("confirm")?.boolValue ?: false
            when {
                !confirm -> confirmRequired("Reboot")
                serverName.isBlank() -> requiredArgumentError("serverName")
                else -> operatorActionResult(gracefulNodeShutdown(serverName, drainTimeout, reboot = true))
            }
        }
    ))

    registerTool(McpTool(
        name = "servers.shutdown",
        description = "Shutdown a server gracefully (cordon/drain then SSH shutdown) via shared gracefulNodeShutdown service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("serverName", buildJsonObject {
                    put("type", "string")
                    put("description", "Name of the node to shutdown")
                })
                put("drainTimeoutSeconds", buildJsonObject {
                    put("type", "integer")
                    put("description", "Seconds to wait for drain completion (0-1800)")
                    put("default", 60)
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Set to true to confirm this destructive operation")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("serverName"))
            }
        },
        requiredRole = AdminRole.OPERATOR,
        handler = { _, args ->
            val serverName = args?.get("serverName")?.stringValue?.trim() ?: ""
            val drainTimeout = (args?.get("drainTimeoutSeconds")?.intValue ?: 60).coerceIn(0, 1800)
            val confirm = args?.get("confirm")?.boolValue ?: false
            when {
                !confirm -> confirmRequired("Shutdown")
                serverName.isBlank() -> requiredArgumentError("serverName")
                else -> operatorActionResult(gracefulNodeShutdown(serverName, drainTimeout, reboot = false))
            }
        }
    ))

    registerTool(McpTool(
        name = "pods.restart",
        description = "Restart a pod (deletes the pod; its controller recreates it) via shared deletePod service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("namespace", buildJsonObject {
                    put("type", "string")
                    put("description", "Pod namespace")
                })
                put("podName", buildJsonObject {
                    put("type", "string")
                    put("description", "Pod name")
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Set to true to confirm this destructive operation")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("namespace"))
                add(JsonPrimitive("podName"))
            }
        },
        requiredRole = AdminRole.OPERATOR,
        handler = { _, args ->
            val namespace = args?.get("namespace")?.stringValue?.trim() ?: ""
            val podName = args?.get("podName")?.stringValue?.trim() ?: ""
            val confirm = args?.get("confirm")?.boolValue ?: false
            when {
                !confirm -> confirmRequired("Restart")
                namespace.isBlank() -> requiredArgumentError("namespace")
                podName.isBlank() -> requiredArgumentError("podName")
                else -> operatorActionResult(deletePod(namespace, podName))
            }
        }
    ))
}
