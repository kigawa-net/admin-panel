package net.kigawa.admin.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class CiSecretPolicyEntry(
    val callerRepository: String,
    val allowedSecrets: Set<String>
)

@Serializable
data class CiSecretPolicyEntryDto(
    val callerRepository: String,
    val allowedSecrets: List<String>
)

/** CI-facing secret request body: names of secret bundles the caller wants. Values are never echoed in logs. */
@Serializable
data class CiSecretRequestDto(
    val secrets: List<String>? = null
)

// NOTE: CiTokenPolicy.kt already declares a file-private `json`, so use a distinct name here.
private val secretPolicyJson = Json { ignoreUnknownKeys = true }

/**
 * Secret bundles the broker can vend to CI callers. Values come from env vars
 * (populated via BitwardenSecret sync, see k8s/base/harbor-ci-bws.yaml), so the
 * broker never stores long-lived CI credentials itself — same trust posture as
 * the GitHub App private key used by the ci-token broker.
 */
private fun resolveCiSecretBundle(
    name: String,
    env: (String) -> String? = System::getenv
): Map<String, String>? = when (name) {
    "harbor-ci-credentials" -> {
        val username = env("HARBOR_CI_USER").orEmpty()
        val password = env("HARBOR_CI_PASS").orEmpty()
        if (username.isBlank() || password.isBlank()) null
        else mapOf("username" to username, "password" to password)
    }
    // クラスタの Bitwarden machine account トークン(k8s/base/api-deployment.yaml の
    // BWS_ACCESS_TOKEN ← 全 ns に配布済みの bitwarden-sec)。CI は自分の GitHub Actions
    // OIDC トークンでこのバンドルを要求するので、BWS_ACCESS_TOKEN を GitHub の repo
    // secret に静的に置かなくて済み、クラスタ側でトークンを回転すれば自動で追従する。
    "bws-access-token" -> {
        val token = env("BWS_ACCESS_TOKEN").orEmpty()
        if (token.isBlank()) null
        else mapOf("token" to token)
    }
    else -> null
}

/** Returns the secret values for a bundle, or null when the bundle is unknown or not configured. */
internal fun getCiSecretBundle(
    name: String,
    env: (String) -> String? = System::getenv
): Map<String, String>? = resolveCiSecretBundle(name, env)

/**
 * Per-caller-repository allowlist for the CI-facing secret broker
 * (`POST /api/ci/secrets`). Mirrors ci_token_policy: the verified `repository`
 * claim — not client input — is checked, so this table is the authorization boundary.
 */
private val defaultSecretPolicySeed = CiSecretPolicyEntryDto(
    callerRepository = "kigawa-net/ai-scheduler",
    allowedSecrets = listOf("harbor-ci-credentials")
)

internal suspend fun seedCiSecretPolicyIfEmpty() {
    if (listCiSecretPolicies().isEmpty()) {
        upsertCiSecretPolicy(defaultSecretPolicySeed)
    }
}

suspend fun listCiSecretPolicies(): List<CiSecretPolicyEntryDto> = withDbConnection { conn ->
    conn.prepareStatement(
        "SELECT caller_repository, allowed_secrets FROM ci_secret_policy ORDER BY caller_repository"
    ).use { stmt ->
        stmt.executeQuery().use { rs ->
            val results = mutableListOf<CiSecretPolicyEntryDto>()
            while (rs.next()) {
                results += CiSecretPolicyEntryDto(
                    callerRepository = rs.getString("caller_repository"),
                    allowedSecrets = secretPolicyJson.decodeFromString(rs.getString("allowed_secrets"))
                )
            }
            results
        }
    }
}

private suspend fun getCiSecretPolicy(callerRepository: String): CiSecretPolicyEntry? = withDbConnection { conn ->
    conn.prepareStatement("SELECT allowed_secrets FROM ci_secret_policy WHERE caller_repository = ?").use { stmt ->
        stmt.setString(1, callerRepository)
        stmt.executeQuery().use { rs ->
            if (!rs.next()) {
                null
            } else {
                CiSecretPolicyEntry(
                    callerRepository = callerRepository,
                    allowedSecrets = secretPolicyJson.decodeFromString<List<String>>(rs.getString("allowed_secrets")).toSet()
                )
            }
        }
    }
}

suspend fun upsertCiSecretPolicy(entry: CiSecretPolicyEntryDto) {
    withDbConnection { conn ->
        conn.prepareStatement(
            """
            INSERT INTO ci_secret_policy (caller_repository, allowed_secrets)
            VALUES (?, ?)
            ON DUPLICATE KEY UPDATE allowed_secrets = VALUES(allowed_secrets)
            """.trimIndent()
        ).use { stmt ->
            stmt.setString(1, entry.callerRepository)
            stmt.setString(2, secretPolicyJson.encodeToString(entry.allowedSecrets))
            stmt.executeUpdate()
        }
    }
}

/** Returns true if an entry existed and was removed. */
suspend fun deleteCiSecretPolicy(callerRepository: String): Boolean = withDbConnection { conn ->
    conn.prepareStatement("DELETE FROM ci_secret_policy WHERE caller_repository = ?").use { stmt ->
        stmt.setString(1, callerRepository)
        stmt.executeUpdate() > 0
    }
}

/**
 * Checks a requested secret list against the calling repository's policy entry.
 * Returns null when the request is fully within policy, or an error message otherwise.
 */
suspend fun checkCiSecretRequest(
    callerRepository: String,
    requestedSecrets: List<String>?
): String? {
    val policy = getCiSecretPolicy(callerRepository)
        ?: return "repository '$callerRepository' is not authorized to request CI secrets"

    if (requestedSecrets.isNullOrEmpty()) {
        return "secrets must be specified explicitly"
    }
    val disallowed = requestedSecrets.filterNot { it in policy.allowedSecrets }
    if (disallowed.isNotEmpty()) {
        return "secrets not allowed for '$callerRepository': $disallowed"
    }
    return null
}
