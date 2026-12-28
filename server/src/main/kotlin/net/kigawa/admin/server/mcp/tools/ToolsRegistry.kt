package net.kigawa.admin.server.mcp.tools

import io.ktor.client.HttpClient
import net.kigawa.admin.server.mcp.McpServer
import net.kigawa.admin.server.GithubInstallationQueryService

/**
 * Registers all MCP tools for all roles
 */
fun McpServer.registerAllTools(
    githubInstallationQueries: GithubInstallationQueryService,
    httpClient: HttpClient,
) {
    registerViewerTools(httpClient)
    registerOperatorTools()
    registerAdminTools(githubInstallationQueries, httpClient)
}
