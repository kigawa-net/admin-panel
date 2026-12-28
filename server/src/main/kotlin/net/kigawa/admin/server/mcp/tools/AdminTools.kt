package net.kigawa.admin.server.mcp.tools

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add
import kotlinx.serialization.json.putJsonArray
import net.kigawa.admin.server.AdminRole
import net.kigawa.admin.server.GithubInstallation
import net.kigawa.admin.server.GithubInstallationQueryService
import net.kigawa.admin.server.mcp.CallToolResult
import net.kigawa.admin.server.mcp.McpServer
import net.kigawa.admin.server.mcp.McpTool
import net.kigawa.admin.server.mcp.ToolContent
import net.kigawa.admin.server.mcp.stringValue
import net.kigawa.admin.server.mcp.intValue
import net.kigawa.admin.server.mcp.boolValue

import io.ktor.client.HttpClient
import net.kigawa.admin.server.ActionResultDto
import net.kigawa.admin.server.CreateOrganizationRequest
import net.kigawa.admin.server.CreateUserRequest
import net.kigawa.admin.server.KeycloakUserListDto
import net.kigawa.admin.server.OrganizationListDto
import net.kigawa.admin.server.createKeycloakUser
import net.kigawa.admin.server.createOrganization
import net.kigawa.admin.server.deleteKeycloakUser
import net.kigawa.admin.server.deleteOrganization
import net.kigawa.admin.server.findOrganizationIdByName
import net.kigawa.admin.server.listKeycloakUsers
import net.kigawa.admin.server.listOrganizations
import net.kigawa.admin.server.resetKeycloakUserPassword
import net.kigawa.admin.server.setKeycloakUserEnabled

/**
 * Administrative MCP mutations and inventory placeholders must never imply that
 * a backend action succeeded before #225 connects the actual service.
 * The message excludes user-supplied arguments and credentials.
 */
internal fun unavailableAdminMcpTool(toolName: String): CallToolResult =
    CallToolResult(
        content = listOf(ToolContent.Text(
            text = "operation_unavailable: $toolName is not connected to an execution service"
        )),
        isError = true,
    )

private val adminResultJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal fun adminActionResult(result: ActionResultDto): CallToolResult =
    CallToolResult(
        content = listOf(ToolContent.Text(
            adminResultJson.encodeToString(ActionResultDto.serializer(), result)
        )),
        isError = !result.success
    )

internal fun adminUserListResult(users: KeycloakUserListDto?): CallToolResult =
    if (users == null) {
        CallToolResult(
            content = listOf(ToolContent.Text(
                "operation_unavailable: users.list could not load users from Keycloak"
            )),
            isError = true
        )
    } else {
        CallToolResult(
            content = listOf(ToolContent.Text(
                adminResultJson.encodeToString(KeycloakUserListDto.serializer(), users)
            )),
            isError = false
        )
    }

internal fun adminOrganizationListResult(organizations: OrganizationListDto?): CallToolResult =
    if (organizations == null) {
        CallToolResult(
            content = listOf(ToolContent.Text(
                "operation_unavailable: organizations.list could not load organizations from Keycloak"
            )),
            isError = true
        )
    } else {
        CallToolResult(
            content = listOf(ToolContent.Text(
                adminResultJson.encodeToString(OrganizationListDto.serializer(), organizations)
            )),
            isError = false
        )
    }

internal sealed interface KeycloakUserLookup {
    data class Found(val id: String) : KeycloakUserLookup
    data object NotFound : KeycloakUserLookup
    data object Unavailable : KeycloakUserLookup
}

internal suspend fun lookupKeycloakUserId(client: HttpClient, username: String): KeycloakUserLookup {
    val users = listKeycloakUsers(client) ?: return KeycloakUserLookup.Unavailable
    val id = users.users.firstOrNull { it.username == username }?.id
    return if (id == null) KeycloakUserLookup.NotFound else KeycloakUserLookup.Found(id)
}

internal fun lookupErrorResult(toolName: String, lookup: KeycloakUserLookup): CallToolResult? =
    when (lookup) {
        is KeycloakUserLookup.Found -> null
        KeycloakUserLookup.NotFound -> CallToolResult(
            content = listOf(ToolContent.Text("user_not_found: $toolName target user does not exist")),
            isError = true
        )
        KeycloakUserLookup.Unavailable -> CallToolResult(
            content = listOf(ToolContent.Text("operation_unavailable: $toolName could not look up user")),
            isError = true
        )
    }

private fun requiredAdminArgument(name: String) = CallToolResult(
    content = listOf(ToolContent.Text("$name is required")),
    isError = true
)

private fun adminConfirmRequired(action: String) = CallToolResult(
    content = listOf(ToolContent.Text("$action not confirmed. Set confirm=true to proceed.")),
    isError = true
)

/**
 * Registers all MCP tools for admin role
 */
fun McpServer.registerAdminTools(
    githubInstallationQueries: GithubInstallationQueryService,
    httpClient: HttpClient
) {
    registerTool(McpTool(
        name = "users.list",
        description = "List all users via shared KeycloakAdminApi service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, _ ->
            adminUserListResult(listKeycloakUsers(httpClient))
        }
    ))

    registerTool(McpTool(
        name = "users.create",
        description = "Create a new Keycloak user via shared KeycloakAdminApi service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("username", buildJsonObject {
                    put("type", "string")
                    put("description", "Username")
                })
                put("email", buildJsonObject {
                    put("type", "string")
                    put("description", "Email")
                })
                put("role", buildJsonObject {
                    put("type", "string")
                    put("description", "Role (viewer/operator/admin). Accepted for API compatibility; role mapping is handled by the Keycloak service account policy")
                    putJsonArray("enum") {
                        add(JsonPrimitive("viewer"))
                        add(JsonPrimitive("operator"))
                        add(JsonPrimitive("admin"))
                    }
                })
                put("temporaryPassword", buildJsonObject {
                    put("type", "string")
                    put("description", "Temporary password for the new user")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("username"))
                add(JsonPrimitive("email"))
                add(JsonPrimitive("role"))
                add(JsonPrimitive("temporaryPassword"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, args ->
            val username = args?.get("username")?.stringValue?.trim() ?: ""
            val email = args?.get("email")?.stringValue?.trim() ?: ""
            val temporaryPassword = args?.get("temporaryPassword")?.stringValue ?: ""
            when {
                username.isBlank() -> requiredAdminArgument("username")
                email.isBlank() -> requiredAdminArgument("email")
                temporaryPassword.isBlank() -> requiredAdminArgument("temporaryPassword")
                else -> adminActionResult(createKeycloakUser(httpClient, CreateUserRequest(
                    username = username,
                    email = email,
                    temporaryPassword = temporaryPassword
                )))
            }
        }
    ))

    registerTool(McpTool(
        name = "users.enable",
        description = "Enable a Keycloak user via shared KeycloakAdminApi service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("username", buildJsonObject {
                    put("type", "string")
                    put("description", "Username")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("username"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, args ->
            val username = args?.get("username")?.stringValue?.trim() ?: ""
            if (username.isBlank()) {
                requiredAdminArgument("username")
            } else {
                val lookup = lookupKeycloakUserId(httpClient, username)
                lookupErrorResult("users.enable", lookup) ?: adminActionResult(
                    setKeycloakUserEnabled(httpClient, (lookup as KeycloakUserLookup.Found).id, enabled = true)
                )
            }
        }
    ))

    registerTool(McpTool(
        name = "users.disable",
        description = "Disable a Keycloak user via shared KeycloakAdminApi service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("username", buildJsonObject {
                    put("type", "string")
                    put("description", "Username")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("username"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, args ->
            val username = args?.get("username")?.stringValue?.trim() ?: ""
            if (username.isBlank()) {
                requiredAdminArgument("username")
            } else {
                val lookup = lookupKeycloakUserId(httpClient, username)
                lookupErrorResult("users.disable", lookup) ?: adminActionResult(
                    setKeycloakUserEnabled(httpClient, (lookup as KeycloakUserLookup.Found).id, enabled = false)
                )
            }
        }
    ))

    registerTool(McpTool(
        name = "users.resetPassword",
        description = "Reset a Keycloak user password via shared KeycloakAdminApi service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("username", buildJsonObject {
                    put("type", "string")
                    put("description", "Username")
                })
                put("newPassword", buildJsonObject {
                    put("type", "string")
                    put("description", "New password")
                })
                put("temporary", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Require password change on next login")
                    put("default", true)
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("username"))
                add(JsonPrimitive("newPassword"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, args ->
            val username = args?.get("username")?.stringValue?.trim() ?: ""
            val newPassword = args?.get("newPassword")?.stringValue ?: ""
            val temporary = args?.get("temporary")?.boolValue ?: true
            when {
                username.isBlank() -> requiredAdminArgument("username")
                newPassword.isBlank() -> requiredAdminArgument("newPassword")
                else -> {
                    val lookup = lookupKeycloakUserId(httpClient, username)
                    lookupErrorResult("users.resetPassword", lookup) ?: adminActionResult(
                        resetKeycloakUserPassword(
                            httpClient,
                            (lookup as KeycloakUserLookup.Found).id,
                            newPassword,
                            temporary
                        )
                    )
                }
            }
        }
    ))

    registerTool(McpTool(
        name = "users.delete",
        description = "Delete a Keycloak user via shared KeycloakAdminApi service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("username", buildJsonObject {
                    put("type", "string")
                    put("description", "Username")
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Confirm deletion")
                    put("default", false)
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("username"))
                add(JsonPrimitive("confirm"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, args ->
            val username = args?.get("username")?.stringValue?.trim() ?: ""
            val confirm = args?.get("confirm")?.boolValue ?: false
            when {
                !confirm -> adminConfirmRequired("Deletion")
                username.isBlank() -> requiredAdminArgument("username")
                else -> {
                    val lookup = lookupKeycloakUserId(httpClient, username)
                    lookupErrorResult("users.delete", lookup) ?: adminActionResult(
                        deleteKeycloakUser(httpClient, (lookup as KeycloakUserLookup.Found).id)
                    )
                }
            }
        }
    ))

    registerTool(McpTool(
        name = "organizations.list",
        description = "List all organizations via shared OrganizationAdminApi service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, _ ->
            adminOrganizationListResult(listOrganizations(httpClient))
        }
    ))

    registerTool(McpTool(
        name = "organizations.create",
        description = "Create a new organization via shared OrganizationAdminApi service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("name", buildJsonObject {
                    put("type", "string")
                    put("description", "Organization name")
                })
                put("domain", buildJsonObject {
                    put("type", "string")
                    put("description", "Domain")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("name"))
                add(JsonPrimitive("domain"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, args ->
            val name = args?.get("name")?.stringValue?.trim() ?: ""
            val domain = args?.get("domain")?.stringValue?.trim() ?: ""
            when {
                name.isBlank() -> requiredAdminArgument("name")
                domain.isBlank() -> requiredAdminArgument("domain")
                else -> adminActionResult(createOrganization(httpClient, CreateOrganizationRequest(name, domain)))
            }
        }
    ))

    registerTool(McpTool(
        name = "organizations.delete",
        description = "Delete an organization by name via shared OrganizationAdminApi service",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("name", buildJsonObject {
                    put("type", "string")
                    put("description", "Organization name")
                })
                put("confirm", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Confirm deletion")
                    put("default", false)
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("name"))
                add(JsonPrimitive("confirm"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, args ->
            val name = args?.get("name")?.stringValue?.trim() ?: ""
            val confirm = args?.get("confirm")?.boolValue ?: false
            when {
                !confirm -> adminConfirmRequired("Deletion")
                name.isBlank() -> requiredAdminArgument("name")
                else -> {
                    val orgId = findOrganizationIdByName(httpClient, name)
                    if (orgId == null) {
                        CallToolResult(
                            content = listOf(ToolContent.Text(
                                "operation_unavailable: organizations.delete could not resolve target organization"
                            )),
                            isError = true
                        )
                    } else {
                        adminActionResult(deleteOrganization(httpClient, orgId))
                    }
                }
            }
        }
    ))

    registerTool(McpTool(
        name = "github_app.installations.list",
        description = "List GitHub App installations",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
        requiredRole = AdminRole.ADMIN,
        handler = { _, _ ->
            try {
                githubInstallationsToMcpResult(githubInstallationQueries.list())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallToolResult(
                    content = listOf(ToolContent.Text(
                        text = "backend_unavailable: GitHub App installation inventory could not be loaded"
                    )),
                    isError = true
                )
            }
        }
    ))

    registerTool(McpTool(
        name = "github_app.ci_token.get",
        description = "Get CI token policy for GitHub App (currently unavailable: backend not connected)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("installationId", buildJsonObject {
                    put("type", "integer")
                    put("description", "Installation ID")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("installationId"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { context, args ->
            val installationId = args?.get("installationId")?.intValue ?: 0
            unavailableAdminMcpTool("github_app.ci_token.get")
        }
    ))

    registerTool(McpTool(
        name = "github_app.ci_token.set",
        description = "Set CI token policy for GitHub App (currently unavailable: backend not connected)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("installationId", buildJsonObject {
                    put("type", "integer")
                    put("description", "Installation ID")
                })
                put("ttlMinutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "Token TTL in minutes")
                    put("default", 60)
                })
                put("repositories", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject { put("type", "string") })
                    put("description", "Repository names (empty = all)")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("installationId"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { context, args ->
            val installationId = args?.get("installationId")?.intValue ?: 0
            unavailableAdminMcpTool("github_app.ci_token.set")
        }
    ))

    registerTool(McpTool(
        name = "github_app.ci_token.delete",
        description = "Delete CI token policy for GitHub App (currently unavailable: backend not connected)",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("installationId", buildJsonObject {
                    put("type", "integer")
                    put("description", "Installation ID")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("installationId"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { context, args ->
            val installationId = args?.get("installationId")?.intValue ?: 0
            unavailableAdminMcpTool("github_app.ci_token.delete")
        }
    ))

    registerTool(McpTool(
        name = "list_ci_policies",
        description = "List all CI token policies",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
        },
        requiredRole = AdminRole.ADMIN,
        handler = { context, _ ->
            try {
                val policies = net.kigawa.admin.server.listCiTokenPolicies()
                // ToolContent.Text に生のテキストを入れる。以前はここでも
                // {"type":"text",...} を自前で組んでいたため、
                // シリアライザ側の型判定と重なり二重エンコードになっていた。
                val text = policies.joinToString("\n") { "${it.callerRepository}: ${it.allowedOwner}" }
                CallToolResult(
                    content = listOf(ToolContent.Text(text = text)),
                    isError = false
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ciPolicyFailureResult("list")
            }
        }
    ))

    registerTool(McpTool(
        name = "put_ci_policy",
        description = "Create or update a CI token policy",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("callerRepository", buildJsonObject {
                    put("type", "string")
                    put("description", "Caller repository (e.g. OneServerMC/RpgCore)")
                })
                put("allowedOwner", buildJsonObject {
                    put("type", "string")
                    put("description", "Allowed owner")
                })
                put("allowedRepositories", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject { put("type", "string") })
                    put("description", "Allowed repositories")
                })
                put("allowedPermissions", buildJsonObject {
                    put("type", "object")
                    put("description", "Allowed permissions")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("callerRepository"))
                add(JsonPrimitive("allowedOwner"))
                add(JsonPrimitive("allowedRepositories"))
                add(JsonPrimitive("allowedPermissions"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { context, args ->
            try {
                val callerRepository = args?.get("callerRepository")?.stringValue ?: ""
                val allowedOwner = args?.get("allowedOwner")?.stringValue ?: ""
                val allowedRepositories = args?.get("allowedRepositories")?.let { element ->
                    (element as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
                } ?: emptyList()
                val allowedPermissions = args?.get("allowedPermissions")?.let { element ->
                    (element as? kotlinx.serialization.json.JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.content ?: "" } ?: emptyMap()
                } ?: emptyMap()

                if (callerRepository.isBlank() || allowedOwner.isBlank()) {
                    CallToolResult(
                        content = listOf(ToolContent.Text(text = "callerRepository and allowedOwner are required")),
                        isError = true
                    )
                } else {
                    val entry = net.kigawa.admin.server.CiTokenPolicyEntryDto(
                        callerRepository = callerRepository,
                        allowedOwner = allowedOwner,
                        allowedRepositories = allowedRepositories,
                        allowedPermissions = allowedPermissions
                    )
                    net.kigawa.admin.server.upsertCiTokenPolicy(entry)
                    CallToolResult(
                        content = listOf(ToolContent.Text(text = "CI token policy updated for $callerRepository")),
                        isError = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ciPolicyFailureResult("update")
            }
        }
    ))

    registerTool(McpTool(
        name = "delete_ci_policy",
        description = "Delete a CI token policy",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("callerRepository", buildJsonObject {
                    put("type", "string")
                    put("description", "Caller repository to delete")
                })
            })
            putJsonArray("required") {
                add(JsonPrimitive("callerRepository"))
            }
        },
        requiredRole = AdminRole.ADMIN,
        handler = { context, args ->
            try {
                val callerRepository = args?.get("callerRepository")?.stringValue ?: ""
                if (callerRepository.isBlank()) {
                    CallToolResult(
                        content = listOf(ToolContent.Text(text = "callerRepository is required")),
                        isError = true
                    )
                } else {
                    val deleted = net.kigawa.admin.server.deleteCiTokenPolicy(callerRepository)
                    CallToolResult(
                        content = listOf(ToolContent.Text(text = if (deleted) "CI token policy deleted for $callerRepository" else "No such policy: $callerRepository")),
                        isError = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ciPolicyFailureResult("delete")
            }
        }
    ))
}
/**
 * No token or private-key material is present in the installation inventory DTO.
 * Keep serialization centralized so MCP never returns fabricated installation status.
 */
internal fun githubInstallationsToMcpResult(installations: List<GithubInstallation>): CallToolResult =
    CallToolResult(
        content = listOf(ToolContent.Text(text = Json.encodeToString(installations))),
        isError = false,
    )

/** Never include database/driver exception messages in MCP tool responses. */
internal fun ciPolicyFailureResult(operation: String): CallToolResult =
    CallToolResult(
        content = listOf(ToolContent.Text(
            text = "backend_unavailable: CI token policy $operation failed"
        )),
        isError = true,
    )
