package net.kigawa.admin.server

import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CiSecretPolicyTest {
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
