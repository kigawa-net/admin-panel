package net.kigawa.admin.integrations

import net.kigawa.admin.auth.RbacPermissions
import net.kigawa.admin.auth.rbacPermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #257 External Console Registry の negative tests。
 * 信頼済み設定・URL・opaque IDの検証がfail-closedであることを確認する。
 */
class ConsoleRegistryTest {
    private val viewer = rbacPermissions(setOf("viewer"))
    private val admin = rbacPermissions(setOf("admin"))

    private fun validEntry(
        enabled: Boolean = true,
        baseUrl: String? = "https://exkes.kigawa.net",
        capability: Set<String> = setOf(CAPABILITY_ROOT),
        visibility: ConsoleVisibility = ConsoleVisibility.VIEWER,
    ) = ConsoleEntry(
        id = "exkes",
        displayName = "Execution Runtime / exkes",
        environment = DeploymentEnvironment.MAIN,
        publicBaseUrl = baseUrl?.let { normalizeTrustedBaseUrl(it) },
        enabled = enabled,
        capability = capability,
        visibility = visibility,
    )

    private fun validConfig(env: String = "main", baseUrl: String? = "https://exkes.kigawa.net") = """
        {
          "environment": "$env",
          "consoles": [
            {
              "id": "exkes",
              "enabled": true,
              "publicBaseUrl": ${baseUrl?.let { "\"$it\"" } ?: "null"},
              "capability": ["console.root"],
              "visibility": "VIEWER"
            }
          ]
        }
    """.trimIndent()

    // --- 信頼済み設定の解決 ---

    @Test
    fun `unset config disables all known consoles in expected environment`() {
        val entries = parseConsoleRegistry(null, DeploymentEnvironment.MAIN)
        assertEquals(listOf("exkes", "recl", "ai-scheduler"), entries.map { it.id })
        assertTrue(entries.all { !it.enabled && it.publicBaseUrl == null })
        assertTrue(entries.all { it.environment == DeploymentEnvironment.MAIN })
    }

    @Test
    fun `malformed config fails closed`() {
        val entries = parseConsoleRegistry("{not json", DeploymentEnvironment.MAIN)
        assertTrue(entries.all { !it.enabled && it.publicBaseUrl == null })
    }

    @Test
    fun `environment mismatch fails closed`() {
        val entries = parseConsoleRegistry(validConfig(env = "stg"), DeploymentEnvironment.MAIN)
        assertTrue(entries.all { !it.enabled && it.publicBaseUrl == null })
    }

    @Test
    fun `valid config resolves console entry and ignores unknown ids`() {
        val entries = parseConsoleRegistry(validConfig(), DeploymentEnvironment.MAIN)
        val exkes = entries.single { it.id == "exkes" }
        assertTrue(exkes.enabled)
        assertEquals("https://exkes.kigawa.net", exkes.publicBaseUrl)
        assertEquals(setOf(CAPABILITY_ROOT), exkes.capability)
        assertFalse(entries.single { it.id == "recl" }.enabled, "unlisted console must stay disabled")
    }

    // --- base URL allowlist / injection ---

    @Test
    fun `base url accepts allowlisted https origin`() {
        assertEquals("https://exkes.kigawa.net", normalizeTrustedBaseUrl("https://exkes.kigawa.net"))
        assertEquals("https://exkes.kigawa.net", normalizeTrustedBaseUrl("https://exkes.kigawa.net/"))
        assertEquals("https://exkes.kigawa.net", normalizeTrustedBaseUrl("https://EXKES.KIGAWA.NET"))
    }

    @Test
    fun `base url rejects untrusted schemes hosts and injections`() {
        val bad = listOf(
            "http://exkes.kigawa.net",
            "https://evil.example.com",
            "https://kigawa.net.evil.com",
            "https://evil-kigawa.net",
            "https://exkes.kigawa.net@evil.com",
            "https://user:pass@exkes.kigawa.net",
            "https://exkes.kigawa.net/path",
            "https://exkes.kigawa.net/?token=abc",
            "https://exkes.kigawa.net/#frag",
            "https://exkes.kigawa.net?x=1",
            "https://exkes.kigawa.net:8443",
            "https://exkes..kigawa.net",
            "https://-bad.kigawa.net",
            "javascript:alert(1)",
            "https://exkes.kigawa.net\\@evil.com",
            "https://localhost",
            "https://127.0.0.1",
            "",
            "   ",
            null,
        )
        for (raw in bad) {
            assertNull(normalizeTrustedBaseUrl(raw), "must reject: $raw")
        }
    }

    // --- opaque ID ---

    @Test
    fun `opaque id accepts only safe identifiers`() {
        assertTrue(isOpaqueId("ws_123-abc"))
        assertTrue(isOpaqueId("A1"))
        assertFalse(isOpaqueId(null))
        assertFalse(isOpaqueId(""))
        assertFalse(isOpaqueId("../etc"))
        assertFalse(isOpaqueId("a/b"))
        assertFalse(isOpaqueId("a?b=1"))
        assertFalse(isOpaqueId("a#b"))
        assertFalse(isOpaqueId("a b"))
        assertFalse(isOpaqueId("a%2Fb"))
        assertFalse(isOpaqueId("-start"))
        assertFalse(isOpaqueId("x".repeat(129)))
    }

    // --- link resolution ---

    @Test
    fun `root link available only when enabled capability and trusted url are present`() {
        val available = buildConsoleRootLink(validEntry(), viewer)
        assertIs<ConsoleLink.Available>(available)
        assertEquals("https://exkes.kigawa.net/", available.url)
        assertEquals(DeploymentEnvironment.MAIN, available.environment)

        assertIs<ConsoleLink.Disabled>(buildConsoleRootLink(validEntry(enabled = false), viewer))
        assertIs<ConsoleLink.Disabled>(buildConsoleRootLink(validEntry(capability = emptySet()), viewer))
        assertIs<ConsoleLink.Disabled>(buildConsoleRootLink(validEntry(baseUrl = "https://evil.example.com"), viewer))
        assertIs<ConsoleLink.Disabled>(buildConsoleRootLink(validEntry(baseUrl = null), viewer))
    }

    @Test
    fun `admin visibility is not visible to viewer`() {
        val entry = validEntry(visibility = ConsoleVisibility.ADMIN)
        assertIs<ConsoleLink.Disabled>(buildConsoleRootLink(entry, viewer))
        assertIs<ConsoleLink.Available>(buildConsoleRootLink(entry, admin))
    }

    @Test
    fun `resource deep link rejects invalid ids and segments and stays disabled`() {
        val entry = validEntry()
        assertIs<ConsoleLink.Disabled>(buildConsoleResourceLink(entry, "workspaces", "../../etc", viewer))
        assertIs<ConsoleLink.Disabled>(buildConsoleResourceLink(entry, "workspaces", "id?token=x", viewer))
        assertIs<ConsoleLink.Disabled>(buildConsoleResourceLink(entry, "../admin", "ws_1", viewer))
        // 正しいopaque IDでもroute contract未確定のため無効(fail-closed)
        val disabled = buildConsoleResourceLink(entry, "workspaces", "ws_1", viewer)
        assertIs<ConsoleLink.Disabled>(disabled)
        assertTrue(disabled.reason.contains("deep link"))
    }

    @Test
    fun `root link never embeds tokens`() {
        val link = buildConsoleRootLink(validEntry(), viewer)
        assertIs<ConsoleLink.Available>(link)
        assertFalse(link.url.contains("token", ignoreCase = true))
        assertFalse(link.url.contains("?"))
        assertFalse(link.url.contains("#"))
    }
}
