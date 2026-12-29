package net.kigawa.admin.server.mcp

import io.ktor.client.HttpClient
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import net.kigawa.admin.server.AdminRole
import net.kigawa.admin.server.GithubInstallationQueryService
import net.kigawa.admin.server.ProtectedResourceMetadata
import net.kigawa.admin.server.requireRole
import net.kigawa.admin.server.mcp.tools.registerAllTools

internal const val MCP_RESOURCE_URL = "https://admin.kigawa.net/mcp"
internal const val MCP_AUTHORIZATION_SERVER = "https://user.kigawa.net/realms/kigawa-net"
internal val MCP_SCOPES = listOf("openid", "profile", "email", "mcp:admin-panel")
internal const val MCP_PROTOCOL_VERSION = "2025-06-18"

/** OAuth 2.0 Protected Resource Metadata (RFC 9728) for MCP clients. */
fun Route.mcpProtectedResourceMetadata() {
    get("/.well-known/oauth-protected-resource") {
        call.respond(
            ProtectedResourceMetadata(
                resource = MCP_RESOURCE_URL,
                authorizationServers = listOf(MCP_AUTHORIZATION_SERVER),
                scopesSupported = MCP_SCOPES,
                bearerMethodsSupported = listOf("header"),
            )
        )
    }
}

private suspend fun respondProtocolError(
    call: ApplicationCall,
    status: HttpStatusCode,
    code: Int,
    message: String
) {
    if (status == HttpStatusCode.MethodNotAllowed) {
        call.response.header(HttpHeaders.Allow, "POST")
    }
    call.respondTextWithStatus(status, mcpAuthErrorBody(code, message))
}

private suspend fun ApplicationCall.respondTextWithStatus(status: HttpStatusCode, body: String) {
    respondMcpRaw(this, status, body)
}

/**
 * MCP endpoint installation
 *
 * MCP endpoint: /mcp
 * Uses Streamable HTTP transport
 * Must be called inside `authenticate("mcp")` (認証失敗時は401/403 の JSON-RPC エラー本文)。
 */
fun Route.mcpEndpoint(mcpServer: McpServer) {
    // Streamable HTTP without SSE: only POST is supported. GET/DELETE must be an
    // explicit 4xx (405) instead of an ambiguous/HTML error from the server.
    get("/mcp") {
        respondProtocolError(
            call,
            HttpStatusCode.MethodNotAllowed,
            McpErrorCodes.INVALID_REQUEST,
            "Method not allowed: GET is not supported; use POST"
        )
    }
    delete("/mcp") {
        respondProtocolError(
            call,
            HttpStatusCode.MethodNotAllowed,
            McpErrorCodes.INVALID_REQUEST,
            "Method not allowed: DELETE is not supported; use POST"
        )
    }

    // MCP endpoint uses POST for JSON-RPC requests
    post("/mcp") {
        // Require authentication - viewer role is minimum for any MCP access
        val principal = requireRole(AdminRole.VIEWER, jsonRpcErrors = true) ?: return@post

        // MCP-Protocol-Version is optional for compatibility, but an unsupported
        // value must be rejected explicitly instead of being handled silently.
        val protocolVersion = call.request.headers["MCP-Protocol-Version"]
        if (protocolVersion != null && protocolVersion != MCP_PROTOCOL_VERSION) {
            respondProtocolError(
                call,
                HttpStatusCode.BadRequest,
                McpErrorCodes.INVALID_REQUEST,
                "unsupported MCP-Protocol-Version"
            )
            return@post
        }

        val contentType = call.request.headers[HttpHeaders.ContentType].orEmpty()
        if (!contentType.substringBefore(';').trim().equals(ContentType.Application.Json.toString(), ignoreCase = true)) {
            respondProtocolError(
                call,
                HttpStatusCode.UnsupportedMediaType,
                McpErrorCodes.INVALID_REQUEST,
                "Content-Type must be application/json"
            )
            return@post
        }

        val accept = call.request.headers[HttpHeaders.Accept].orEmpty()
        if (!accept.contains("application/json", ignoreCase = true) ||
            !accept.contains("text/event-stream", ignoreCase = true)
        ) {
            respondProtocolError(
                call,
                HttpStatusCode.NotAcceptable,
                McpErrorCodes.INVALID_REQUEST,
                "Accept must include application/json and text/event-stream"
            )
            return@post
        }

        val requestBody = try {
            call.receive<McpRequest>()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            respondProtocolError(
                call,
                HttpStatusCode.BadRequest,
                McpErrorCodes.PARSE_ERROR,
                "Invalid JSON-RPC request body"
            )
            return@post
        }
        if (requestBody.jsonrpc != "2.0" || requestBody.method.isBlank()) {
            respondProtocolError(
                call,
                HttpStatusCode.BadRequest,
                McpErrorCodes.INVALID_REQUEST,
                "Invalid JSON-RPC 2.0 request"
            )
            return@post
        }

        // 通知(id なし、または notifications/*)には JSON-RPC の応答を返さず、
        // Streamable HTTP の仕様どおり本文なしの 202 Accepted を返す。
        if (requestBody.id == null || requestBody.method.startsWith("notifications/")) {
            call.respond(HttpStatusCode.Accepted)
            return@post
        }

        val response = mcpServer.handleCall(call, principal, requestBody)
        respondMcp(call, response)
    }
}

/**
 * MCP Server instance - singleton per application
 */
object McpServerInstance {
    @Volatile
    private var instance: McpServer? = null

    fun getInstance(): McpServer {
        return instance ?: synchronized(this) {
            instance ?: McpServer().also { instance = it }
        }
    }

    fun initialize(githubInstallationQueries: GithubInstallationQueryService, httpClient: HttpClient) {
        getInstance().registerAllTools(githubInstallationQueries, httpClient)
    }
}
