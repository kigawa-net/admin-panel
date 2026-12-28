package net.kigawa.admin.server

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WatchdogNotifyTest {
    private val now = Instant.parse("2026-12-28T00:00:00Z")

    @Test
    fun `does not notify while pings are fresh`() {
        val lastPing = now.minusSeconds(5 * 60)
        assertFalse(shouldNotifyWatchdogStale(lastPing, null, now))
    }

    @Test
    fun `notifies when the ping is stale and never notified`() {
        val lastPing = now.minusSeconds(WATCHDOG_STALE_AFTER_SECONDS + 60)
        assertTrue(shouldNotifyWatchdogStale(lastPing, null, now))
    }

    @Test
    fun `does not notify twice within the repeat interval`() {
        val lastPing = now.minusSeconds(30 * 60)
        val notified = now.minusSeconds(5 * 60)
        assertFalse(shouldNotifyWatchdogStale(lastPing, notified, now))
    }

    @Test
    fun `notifies again after the repeat interval`() {
        val lastPing = now.minusSeconds(8 * 60 * 60)
        val notified = now.minusSeconds(WATCHDOG_NOTIFY_REPEAT_SECONDS + 60 * 60)
        assertTrue(shouldNotifyWatchdogStale(lastPing, notified, now))
    }

    @Test
    fun `notifies when pings resumed after the last notification and then stopped again`() {
        val notified = now.minusSeconds(2 * 60 * 60)
        val lastPing = now.minusSeconds(WATCHDOG_STALE_AFTER_SECONDS + 60) // 通知より新しいping
        assertTrue(shouldNotifyWatchdogStale(lastPing, notified, now))
    }

    @Test
    fun `notifies once when a ping was never received`() {
        assertTrue(shouldNotifyWatchdogStale(null, null, now))
        assertFalse(shouldNotifyWatchdogStale(null, now.minusSeconds(60 * 60), now))
        assertTrue(shouldNotifyWatchdogStale(null, now.minusSeconds(WATCHDOG_NOTIFY_REPEAT_SECONDS + 60), now))
    }

    @Test
    fun `message includes the last ping age`() {
        val lastPing = now.minusSeconds(42 * 60)
        val message = buildWatchdogStaleNotification(lastPing, now)
        assertContains(message, "Watchdog")
        assertContains(message, "42分前")
        assertContains(message, "15分以上")
    }

    @Test
    fun `message handles a missing ping`() {
        val message = buildWatchdogStaleNotification(null, now)
        assertContains(message, "最終受信: なし")
    }
}
