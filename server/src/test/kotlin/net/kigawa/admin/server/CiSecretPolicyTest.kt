package net.kigawa.admin.server

import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CiSecretPolicyTest {
    @Test
    fun `resolves bws-access-token bundle from env`() {
        val bundle = getCiSecretBundle("bws-access-token") { key ->
            if (key == "BWS_ACCESS_TOKEN") "test-token" else null
        }
        assertEquals(mapOf("token" to "test-token"), bundle)
    }

    @Test
    fun `returns null for bws-access-token when env is blank`() {
        assertNull(getCiSecretBundle("bws-access-token") { "" })
    }

    @Test
    fun `allows a request fully within policy`() = runBlocking {
        val error = checkCiSecretRequest(
            callerRepository = "kigawa-net/ai-scheduler",
            requestedSecrets = listOf("harbor-ci-credentials")
        )
        assertNull(error)
    }

    @Test
    fun `rejects an unknown caller repository`() = runBlocking {
        val error = checkCiSecretRequest(
            callerRepository = "someone/unrelated",
            requestedSecrets = listOf("harbor-ci-credentials")
        )
        assertTrue(error?.contains("not authorized") == true)
    }

    @Test
    fun `rejects a secret outside the allowlist`() = runBlocking {
        val error = checkCiSecretRequest(
            callerRepository = "kigawa-net/ai-scheduler",
            requestedSecrets = listOf("harbor-ci-credentials", "root-password")
        )
        assertTrue(error?.contains("root-password") == true)
    }

    @Test
    fun `rejects an empty request`() = runBlocking {
        val error = checkCiSecretRequest(
            callerRepository = "kigawa-net/ai-scheduler",
            requestedSecrets = emptyList()
        )
        assertTrue(error != null)
    }
}
