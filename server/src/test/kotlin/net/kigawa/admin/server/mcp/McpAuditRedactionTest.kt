package net.kigawa.admin.server.mcp

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import com.auth0.jwk.Jwk
import com.auth0.jwk.JwkProvider
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.kigawa.admin.server.AdminRole
import net.kigawa.admin.server.RbacConfig
import net.kigawa.admin.server.TokenFactory
import net.kigawa.admin.server.mcpJwt
import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [#234] MCP の監査ログとエラーレスポンスに tool 引数・機密値が出ないこと。
 *
 * - tools/call の引数に password / accessToken / clientSecret を含めても
 *   `audit` ロガー出力に値が含まれない (arguments は渡さない設計の回帰防止)。
 * - tool が秘密値を含む例外を投げても、MCP 応答は定型文のみで例外本文を
 *   含まず、監査ログにも例外種別名だけを残す。
 * - 権限拒否の監査にも引数・機密値が出ない。
 */
class McpAuditRedactionTest {
    private val tokens = TokenFactory()

    /** `audit` ロガーの出力をメモリに集める logback アペンダ。 */
    private class CapturingAppender : AppenderBase<ILoggingEvent>() {
        val messages = mutableListOf<String>()
        override fun append(event: ILoggingEvent) {
            synchronized(messages) { messages += event.formattedMessage }
        }

        fun snapshot(): List<String> = synchronized(messages) { messages.toList() }
    }

    private fun probeServer(): McpServer {
        val server = McpServer()
        val schema = buildJsonObject { put("type", "object") }
        server.registerTool(
            McpTool(
                name = "probe.ok",
                description = "audit redaction probe (success)",
                inputSchema = schema,
                requiredRole = AdminRole.VIEWER,
                handler = { _, _ ->
                    CallToolResult(
                        content = listOf(ToolContent.Text("probe ok")),
                        isError = false
                    )
                }
            )
        )
        server.registerTool(
            McpTool(
                name = "probe.boom",
                description = "audit redaction probe (throws with secret in message)",
                inputSchema = schema,
                requiredRole = AdminRole.VIEWER,
                handler = { _, _ ->
                    throw IllegalStateException("boom password=$SECRET_PW token=$SECRET_TOKEN")
                }
            )
        )
        server.registerTool(
            McpTool(
                name = "probe.admin",
                description = "audit redaction probe (admin only)",
                inputSchema = schema,
                requiredRole = AdminRole.ADMIN,
                handler = { _, _ ->
                    CallToolResult(
                        content = listOf(ToolContent.Text("probe admin")),
                        isError = false
                    )
                }
            )
        )
        return server
    }

    private fun Application.auditTestModule(server: McpServer) {
        install(ContentNegotiation) {
            json(
                Json {
                    ignoreUnknownKeys = true
                    serializersModule = mcpSerializersModule
                }
            )
        }
        install(Authentication) {
            mcpJwt(testConfig(), StaticJwkProvider(tokens.jwk(tokens.kid)))
        }
        routing {
            authenticate("mcp") {
                mcpEndpoint(server)
            }
        }
    }

    /** 監査キャプチャ付きで1回だけ tools/call を投げ、応答本文と監査出力を返す。 */
    private fun toolsCall(tool: String, argumentsJson: String): Pair<String, List<String>> = runBlocking {
        val auditLogger = LoggerFactory.getLogger("audit") as Logger
        val appender = CapturingAppender()
        appender.start()
        auditLogger.addAppender(appender)
        try {
            var body = ""
            testApplication {
                application { auditTestModule(probeServer()) }
                val res = client.post("/mcp") {
                    contentType(ContentType.Application.Json)
                    header(HttpHeaders.Accept, "application/json, text/event-stream")
                    header(HttpHeaders.Authorization, "Bearer ${viewerToken()}")
                    setBody(
                        """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":$tool,"arguments":$argumentsJson}}"""
                    )
                }
                body = res.bodyAsText()
            }
            body to appender.snapshot()
        } finally {
            auditLogger.detachAppender(appender)
            appender.stop()
        }
    }

    private fun viewerToken() = tokens.token(iss = ISSUER, aud = listOf(MCP_AUDIENCE), roles = listOf("viewer"))

    private fun secretArguments() = buildJsonObject {
        put("nodeName", "test-node")
        put("password", SECRET_PW)
        put("accessToken", SECRET_TOKEN)
        put("clientSecret", SECRET_CLIENT)
    }.toString()

    private fun assertNoSecrets(text: String, where: String) {
        for (secret in SECRETS) {
            assertTrue(!text.contains(secret), "$where must not contain secret value: $text")
        }
    }

    @Test
    fun `tools-call success never writes arguments or secrets to audit log`() {
        val (body, auditLines) = toolsCall("\"probe.ok\"", secretArguments())
        assertNoSecrets(body, "tools/call response")
        val toolAudits = auditLines.filter { it.contains("mcp.tool.call") && it.contains("probe.ok") }
        assertTrue(toolAudits.isNotEmpty(), "expected mcp.tool.call audit for probe.ok: $auditLines")
        for (line in toolAudits) {
            assertNoSecrets(line, "audit log")
        }
    }

    @Test
    fun `tool exception message is not exposed to client or audit log`() {
        val (body, auditLines) = toolsCall("\"probe.boom\"", secretArguments())
        val json = Json.parseToJsonElement(body).jsonObject
        val error = json["error"]?.jsonObject
        assertTrue(error != null, "expected JSON-RPC error: $body")
        assertEquals(McpErrorCodes.INTERNAL_ERROR, error.getValue("code").jsonPrimitive.int)
        assertNoSecrets(body, "tools/call error response")
        assertTrue(
            !body.contains("boom password="),
            "exception message must not leak to client: $body"
        )
        val toolAudits = auditLines.filter { it.contains("mcp.tool.call") && it.contains("probe.boom") }
        assertTrue(toolAudits.isNotEmpty(), "expected mcp.tool.call audit for probe.boom: $auditLines")
        for (line in toolAudits) {
            assertNoSecrets(line, "audit log")
            assertTrue(
                !line.contains("boom password="),
                "exception message must not reach audit log: $line"
            )
        }
    }

    @Test
    fun `permission-denied audit omits arguments and secrets`() {
        val (body, auditLines) = toolsCall("\"probe.admin\"", secretArguments())
        val json = Json.parseToJsonElement(body).jsonObject
        val error = json["error"]?.jsonObject
        assertTrue(error != null, "expected JSON-RPC error: $body")
        assertEquals(McpErrorCodes.PERMISSION_DENIED, error.getValue("code").jsonPrimitive.int)
        assertNoSecrets(body, "permission-denied response")
        val toolAudits = auditLines.filter { it.contains("mcp.tool.call") && it.contains("probe.admin") }
        assertTrue(toolAudits.isNotEmpty(), "expected mcp.tool.call audit for probe.admin: $auditLines")
        for (line in toolAudits) {
            assertTrue(line.contains("permission_denied"), "expected permission_denied result: $line")
            assertNoSecrets(line, "audit log")
        }
    }

    private class StaticJwkProvider(private val jwk: Jwk) : JwkProvider {
        override fun get(keyId: String?): Jwk = jwk
    }

    private fun testConfig() = RbacConfig(
        jwksUrl = "https://example.invalid/jwks",
        issuer = ISSUER,
        audience = "admin-panel",
        azp = null,
        rbacEnforced = true
    )

    companion object {
        private const val ISSUER = "https://example.invalid/realms/test"
        private const val MCP_AUDIENCE = "https://admin.kigawa.net/mcp"
        private const val SECRET_PW = "s3cr3t-pw-7f3a9c-redaction-probe"
        private const val SECRET_TOKEN = "tok-access-9b2c4d-redaction-probe"
        private const val SECRET_CLIENT = "cs-client-5d1e8f-redaction-probe"
        private val SECRETS = listOf(SECRET_PW, SECRET_TOKEN, SECRET_CLIENT)
    }
}
