package net.kigawa.admin.integrations

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.kigawa.admin.auth.RbacPermissions

/**
 * 外部Console連携(#257)。
 *
 * exkes / recl / ai-scheduler の各Consoleはadmin-panel内のrouteではなく、
 * 独立したService・Issuer・Audience・Resource ACLを持つ。ここでは
 * 「信頼済み設定でallowlist済みのbase URLだけを、表示用ナビゲーションに載せる」
 * ことだけを担う。認証・認可・Resource deep linkの正しさは移動先Consoleが
 * 独自に検証する(admin-panelのログインやRBACを移動先の権限とみなさない)。
 */

/** 外部ConsoleのDeployment環境。stg/mainの取り違えをfail-closedで拒否するために使う。 */
enum class DeploymentEnvironment(val label: String) {
    STG("stg"),
    MAIN("main");

    companion object {
        fun fromLabel(label: String?): DeploymentEnvironment? =
            entries.firstOrNull { it.label == label?.trim()?.lowercase() }
    }
}

/**
 * メニュー表示のUX区分。認可の根拠にはしない(最終的なResource認可は移動先Console)。
 */
enum class ConsoleVisibility {
    VIEWER,
    ADMIN;

    fun isVisibleTo(rbac: RbacPermissions): Boolean = when (this) {
        VIEWER -> rbac.canViewInfrastructure
        ADMIN -> rbac.isAdmin
    }
}

/** 外部Console 1件の解決済みエントリ。publicBaseUrl は検証済み(未設定・不正ならnull)。 */
data class ConsoleEntry(
    val id: String,
    val displayName: String,
    val environment: DeploymentEnvironment,
    val publicBaseUrl: String?,
    val enabled: Boolean,
    val capability: Set<String>,
    val visibility: ConsoleVisibility,
)

/** 外部遷移の結果。Disabled はメニュー上で無効表示し、URLをwindowへ渡さない。 */
sealed interface ConsoleLink {
    data class Available(val url: String, val environment: DeploymentEnvironment) : ConsoleLink
    data class Disabled(val reason: String) : ConsoleLink
}

/** 現在のデプロイ環境(window.__DEPLOYMENT_ENV__)と一致するときだけ有効にする。 */
const val CAPABILITY_ROOT = "console.root"

/** 設定で公開される既知のConsole。未知IDの設定は無視する(任意URLを載せない)。 */
private data class KnownConsole(val id: String, val displayName: String)

private val KNOWN_CONSOLES = listOf(
    KnownConsole("exkes", "Execution Runtime / exkes"),
    KnownConsole("recl", "Memory / recl"),
    KnownConsole("ai-scheduler", "AI Scheduler"),
)

/** 信頼済み設定(JSON)の形式。window.__CONSOLE_REGISTRY__ に文字列で注入する。 */
@Serializable
internal data class ConsoleRegistryConfig(
    val environment: String = "",
    val consoles: List<ConsoleConfigItem> = emptyList(),
)

@Serializable
internal data class ConsoleConfigItem(
    val id: String = "",
    val enabled: Boolean = false,
    val publicBaseUrl: String? = null,
    val capability: List<String> = emptyList(),
    val visibility: String = "VIEWER",
)

private val registryJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/**
 * 信頼済み設定を解決する。未設定・壊れている・環境不一致はすべて
 * 「既知Consoleを無効表示」に倒す(fail-closed)。
 */
fun parseConsoleRegistry(
    jsonText: String?,
    expectedEnvironment: DeploymentEnvironment,
): List<ConsoleEntry> {
    val config = jsonText?.takeIf { it.isNotBlank() }?.let {
        try {
            registryJson.decodeFromString(ConsoleRegistryConfig.serializer(), it)
        } catch (e: Exception) {
            null
        }
    }
    val env = config?.let { DeploymentEnvironment.fromLabel(it.environment) }
    if (config == null || env != expectedEnvironment) {
        return KNOWN_CONSOLES.map { disabledEntry(it, expectedEnvironment) }
    }
    return KNOWN_CONSOLES.map { known ->
        val item = config.consoles.firstOrNull { it.id == known.id }
        if (item == null) {
            disabledEntry(known, expectedEnvironment)
        } else {
            ConsoleEntry(
                id = known.id,
                displayName = known.displayName,
                environment = expectedEnvironment,
                publicBaseUrl = normalizeTrustedBaseUrl(item.publicBaseUrl),
                enabled = item.enabled,
                capability = item.capability.toSet(),
                visibility = parseVisibility(item.visibility),
            )
        }
    }
}

private fun disabledEntry(known: KnownConsole, environment: DeploymentEnvironment) = ConsoleEntry(
    id = known.id,
    displayName = known.displayName,
    environment = environment,
    publicBaseUrl = null,
    enabled = false,
    capability = emptySet(),
    visibility = ConsoleVisibility.VIEWER,
)

private fun parseVisibility(value: String?): ConsoleVisibility = when (value?.trim()?.uppercase()) {
    "ADMIN" -> ConsoleVisibility.ADMIN
    else -> ConsoleVisibility.VIEWER
}

internal fun isAllowlistedHost(host: String): Boolean {
    val normalized = host.lowercase()
    if (normalized == "kigawa.net") return true
    if (!normalized.endsWith(".kigawa.net")) return false
    val label = normalized.removeSuffix(".kigawa.net")
    if (label.isEmpty()) return false
    return label.split('.').all { part ->
        part.isNotEmpty() &&
            part.all { it.isLetterOrDigit() || it == '-' } &&
            !part.startsWith('-') &&
            !part.endsWith('-')
    }
}

/**
 * 信頼済みbase URLの検証。HTTPS・allowlist済みhost・originルートのみ許可し、
 * userinfo/query/fragment/非既定ポート/不正文字を拒否する。
 * 返すのは正規化済み `https://<host>`(末尾スラッシュなし)。不正ならnull。
 */
internal fun normalizeTrustedBaseUrl(raw: String?): String? {
    val value = raw?.trim().orEmpty()
    if (!value.startsWith("https://")) return null
    val rest = value.removePrefix("https://")
    if (rest.isEmpty()) return null
    if (rest.any { it.isWhitespace() || it == '@' || it == '?' || it == '#' || it == '\\' }) return null
    val authority = rest.substringBefore('/')
    val path = rest.removePrefix(authority)
    if (path.isNotEmpty() && path != "/") return null
    if (authority.contains(':')) return null
    if (!isAllowlistedHost(authority)) return null
    return "https://${authority.lowercase()}"
}

private val OPAQUE_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$")

/** Resource識別子はopaque IDのみ許可する(path/query/token/titleを混入させない)。 */
internal fun isOpaqueId(value: String?): Boolean = value != null && OPAQUE_ID_REGEX.matches(value)

/** Console固有builderが扱うresource種別(現状はroute contract未確定のため deep link 無効)。 */
internal val ALLOWED_RESOURCE_SEGMENTS = setOf("workspaces", "runtimes", "executions", "contexts", "repositories", "projects", "jobs")

/** 外部Consoleへのrootリンクを解決する。無効なら理由付きでDisabledを返す。 */
fun buildConsoleRootLink(entry: ConsoleEntry, rbac: RbacPermissions): ConsoleLink {
    if (!entry.visibility.isVisibleTo(rbac)) return ConsoleLink.Disabled("権限がありません")
    if (!entry.enabled) return ConsoleLink.Disabled("この環境では無効です")
    val base = normalizeTrustedBaseUrl(entry.publicBaseUrl)
        ?: return ConsoleLink.Disabled("URLが未設定または信頼できないため利用できません")
    if (CAPABILITY_ROOT !in entry.capability) return ConsoleLink.Disabled("capabilityが未公開です")
    return ConsoleLink.Available("$base/", entry.environment)
}

/**
 * Resource deep link。現段階では先方Consoleのroute contractが確定していないため、
 * opaque IDの検証までは行うが常に無効を返す(fail-closed)。
 */
fun buildConsoleResourceLink(
    entry: ConsoleEntry,
    resourceSegment: String,
    opaqueId: String,
    rbac: RbacPermissions,
): ConsoleLink {
    val root = buildConsoleRootLink(entry, rbac)
    if (root is ConsoleLink.Disabled) return root
    if (resourceSegment !in ALLOWED_RESOURCE_SEGMENTS) return ConsoleLink.Disabled("未対応のresource種別です")
    if (!isOpaqueId(opaqueId)) return ConsoleLink.Disabled("不正なIDです")
    return ConsoleLink.Disabled("resource deep linkはまだ提供されていません")
}

/**
 * window.__CONSOLE_REGISTRY__(JSON文字列)とwindow.__DEPLOYMENT_ENV__ を読む。
 * 未設定なら全disabled。環境ラベルが不正なら全disabled。
 */
fun loadConsoleRegistryFromWindow(): List<ConsoleEntry> {
    val jsonText = js(
        "(typeof window !== 'undefined' && typeof window.__CONSOLE_REGISTRY__ === 'string') ? window.__CONSOLE_REGISTRY__ : null"
    ) as String?
    val envLabel = js(
        "(typeof window !== 'undefined' && typeof window.__DEPLOYMENT_ENV__ === 'string') ? window.__DEPLOYMENT_ENV__ : 'main'"
    ) as String?
    val expected = DeploymentEnvironment.fromLabel(envLabel)
        ?: return KNOWN_CONSOLES.map { disabledEntry(it, DeploymentEnvironment.MAIN) }
    return parseConsoleRegistry(jsonText, expected)
}
