package net.kigawa.admin.server.mcp.tools

import kotlinx.serialization.json.Json
import net.kigawa.admin.server.TrafficPoint
import net.kigawa.admin.server.TrafficResponse
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [#225] `dashboard.getTraffic` は REST `GET /api/traffic` と同じ
 * `queryTraffic()` に接続している。
 */
class ViewerTrafficTest {
    private val decodeJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Test
    fun `format preserves range and series`() {
        val traffic = TrafficResponse(
            rangeMinutes = 60,
            series = listOf(
                TrafficPoint(timestampSeconds = 1700000000L, rxBitsPerSecond = 123.5, txBitsPerSecond = 45.0),
                TrafficPoint(timestampSeconds = 1700000060L, rxBitsPerSecond = 130.0, txBitsPerSecond = 50.5)
            )
        )
        val text = formatTraffic(traffic)
        val decoded = decodeJson.decodeFromString(TrafficResponse.serializer(), text)
        assertEquals(60, decoded.rangeMinutes)
        assertEquals(2, decoded.series.size)
        assertEquals(1700000000L, decoded.series[0].timestampSeconds)
        assertEquals(123.5, decoded.series[0].rxBitsPerSecond)
        assertEquals(50.5, decoded.series[1].txBitsPerSecond)
    }
}
