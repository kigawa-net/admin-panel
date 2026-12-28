package net.kigawa.admin.server

import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.slf4j.Logger
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant

/**
 * k8s-system#220: AlertmanagerのWatchdogアラート(評価パイプラインが生きている限り常時
 * firingするダミーアラート)をdead man's switchとして利用するための受信口。Alertmanager
 * からのWebhookをここで受け止め、最終受信時刻をDBに記録する。一定時間pingが来なければ
 * 「Alertmanager/Prometheus自体が落ちている」とみなせる。
 *
 * MariaDB未設定(isDatabaseConfigured=false)の環境では機能全体を無効化する(他の機能と
 * 同じ方針)。WATCHDOG_WEBHOOK_SECRET未設定の環境でも同様に無効化する。
 */
private val watchdogWebhookSecret = System.getenv("WATCHDOG_WEBHOOK_SECRET")

internal val isWatchdogConfigured: Boolean get() = !watchdogWebhookSecret.isNullOrBlank()

/** Watchdogのrepeat_intervalを5分に設定している前提で、その3倍の余裕を見る。 */
internal const val WATCHDOG_STALE_AFTER_SECONDS = 15L * 60

/**
 * k8s-system#220(続き): pingが止まったことをDiscordへ通知するWebhook URL。
 * admin-panel-watchdog-notify Secret の webhook-url キー(Alertmanagerのdiscord receiverと
 * 同じWebhook)。未設定なら通知機能だけ無効化する。
 */
private val watchdogNotifyWebhookUrl = System.getenv("WATCHDOG_NOTIFY_WEBHOOK_URL")

internal val isWatchdogNotifyConfigured: Boolean
    get() = isWatchdogConfigured && isDatabaseConfigured && !watchdogNotifyWebhookUrl.isNullOrBlank()

/** 同じ障害で通知を連投しないよう、前回通知からこれだけ空いてもstaleなら再送する。 */
internal const val WATCHDOG_NOTIFY_REPEAT_SECONDS = 6L * 60 * 60

/** 通知チェックの間隔。pingのrepeat_interval(5分)より十分短くして検知を遅らせない。 */
internal const val WATCHDOG_NOTIFY_CHECK_INTERVAL_MS = 60_000L

@Serializable
data class WatchdogStatusDto(
    val configured: Boolean,
    /** 最終ping受信からの経過秒数。フロントエンド側で日時パース用の依存を増やさないため、
     * ISO文字列ではなくサーバー側で計算済みの経過秒数を返す。 */
    val secondsSinceLastPing: Long?,
    val staleAfterSeconds: Long,
    val isStale: Boolean,
)

internal fun isValidWatchdogSecret(provided: String?): Boolean {
    val expected = watchdogWebhookSecret
    if (expected.isNullOrBlank() || provided.isNullOrBlank()) return false
    return provided == expected
}

internal suspend fun recordWatchdogPing() {
    if (!isDatabaseConfigured) return
    withDbConnection { conn ->
        conn.prepareStatement(
            """
            INSERT INTO watchdog_ping (id, last_ping_at) VALUES (1, CURRENT_TIMESTAMP)
            ON DUPLICATE KEY UPDATE last_ping_at = CURRENT_TIMESTAMP
            """.trimIndent()
        ).use { it.executeUpdate() }
    }
}

private suspend fun fetchLastWatchdogPing(): Instant? {
    if (!isDatabaseConfigured) return null
    return withDbConnection { conn ->
        conn.prepareStatement("SELECT last_ping_at FROM watchdog_ping WHERE id = 1").use { ps ->
            ps.executeQuery().use { rs ->
                if (rs.next()) rs.getTimestamp("last_ping_at").toInstant() else null
            }
        }
    }
}

internal suspend fun fetchWatchdogStatus(): WatchdogStatusDto {
    if (!isWatchdogConfigured || !isDatabaseConfigured) {
        return WatchdogStatusDto(
            configured = false,
            secondsSinceLastPing = null,
            staleAfterSeconds = WATCHDOG_STALE_AFTER_SECONDS,
            isStale = false
        )
    }
    val last = fetchLastWatchdogPing()
    val secondsSinceLastPing = last?.let { Instant.now().epochSecond - it.epochSecond }
    val isStale = secondsSinceLastPing == null || secondsSinceLastPing > WATCHDOG_STALE_AFTER_SECONDS
    return WatchdogStatusDto(
        configured = true,
        secondsSinceLastPing = secondsSinceLastPing,
        staleAfterSeconds = WATCHDOG_STALE_AFTER_SECONDS,
        isStale = isStale
    )
}

/**
 * k8s-system#220: Watchdogのpingが止まっているときにDiscordへ通知すべきか。
 * - 最終pingから WATCHDOG_STALE_AFTER_SECONDS を超えている(一度も受信していない場合も含む)
 * - まだ通知していない / 通知後にpingが復旧してから再び止まった(pingが通知より新しい)
 *   / 前回通知から WATCHDOG_NOTIFY_REPEAT_SECONDS 経過した
 */
internal fun shouldNotifyWatchdogStale(
    lastPingAt: Instant?,
    lastNotifiedAt: Instant?,
    now: Instant
): Boolean {
    val isStale = lastPingAt == null || now.epochSecond - lastPingAt.epochSecond > WATCHDOG_STALE_AFTER_SECONDS
    if (!isStale) return false
    if (lastNotifiedAt == null) return true
    // pingが復旧してから再び止まった場合は新しい障害として通知する
    if (lastPingAt != null && lastNotifiedAt.isBefore(lastPingAt)) return true
    return now.epochSecond - lastNotifiedAt.epochSecond >= WATCHDOG_NOTIFY_REPEAT_SECONDS
}

internal fun buildWatchdogStaleNotification(lastPingAt: Instant?, now: Instant): String {
    val lastPingText = if (lastPingAt == null) {
        "最終受信: なし"
    } else {
        val minutes = (now.epochSecond - lastPingAt.epochSecond) / 60
        "最終受信: ${lastPingAt}(${minutes}分前)"
    }
    return "🚨 監視パイプライン停止の可能性: Alertmanager/PrometheusからのWatchdog pingが" +
        "${WATCHDOG_STALE_AFTER_SECONDS / 60}分以上届いていません(${lastPingText})。" +
        "監視自体が停止しているため、他のアラートも届かない状態です。"
}

private suspend fun fetchLastWatchdogNotifiedAt(): Instant? {
    if (!isDatabaseConfigured) return null
    return withDbConnection { conn ->
        conn.prepareStatement("SELECT last_notified_at FROM watchdog_notify WHERE id = 1").use { ps ->
            ps.executeQuery().use { rs ->
                if (rs.next()) rs.getTimestamp("last_notified_at")?.toInstant() else null
            }
        }
    }
}

private data class WatchdogNotifyClaim(
    val previousNotifiedAt: Instant?,
    val lastPingAt: Instant?
)

/**
 * 通知の送信権をDBの楽観ロック(CAS)で1レプリカだけに与える。送信前に呼び、
 * 成功したらそのまま、失敗したら releaseWatchdogNotifyClaim で戻す。
 */
private suspend fun claimWatchdogStaleNotification(now: Instant): WatchdogNotifyClaim? {
    if (!isDatabaseConfigured) return null
    val lastPing = fetchLastWatchdogPing()
    val previous = fetchLastWatchdogNotifiedAt()
    if (!shouldNotifyWatchdogStale(lastPing, previous, now)) return null
    val updated = withDbConnection { conn ->
        val sql = if (previous == null) {
            "UPDATE watchdog_notify SET last_notified_at = ? WHERE id = 1 AND last_notified_at IS NULL"
        } else {
            "UPDATE watchdog_notify SET last_notified_at = ? WHERE id = 1 AND last_notified_at = ?"
        }
        conn.prepareStatement(sql).use { ps ->
            ps.setTimestamp(1, Timestamp.from(now))
            if (previous != null) ps.setTimestamp(2, Timestamp.from(previous))
            ps.executeUpdate()
        }
    }
    return if (updated == 1) WatchdogNotifyClaim(previous, lastPing) else null
}

private suspend fun releaseWatchdogNotifyClaim(previousNotifiedAt: Instant?) {
    if (!isDatabaseConfigured) return
    withDbConnection { conn ->
        conn.prepareStatement("UPDATE watchdog_notify SET last_notified_at = ? WHERE id = 1").use { ps ->
            if (previousNotifiedAt == null) {
                ps.setNull(1, Types.TIMESTAMP)
            } else {
                ps.setTimestamp(1, Timestamp.from(previousNotifiedAt))
            }
            ps.executeUpdate()
        }
    }
}

@Serializable
private data class DiscordWebhookPayload(val content: String)

/** WatchdogがstaleならDiscordへ通知する。通知したらtrue。 */
internal suspend fun notifyWatchdogIfStale(
    httpClient: HttpClient,
    logger: Logger,
    now: Instant = Instant.now()
): Boolean {
    if (!isWatchdogNotifyConfigured) return false
    val claim = claimWatchdogStaleNotification(now) ?: return false
    val url = watchdogNotifyWebhookUrl ?: return false
    return try {
        val message = buildWatchdogStaleNotification(claim.lastPingAt, now)
        val response = httpClient.post(url) {
            contentType(ContentType.Application.Json)
            setBody(DiscordWebhookPayload(message))
        }
        if (!response.status.isSuccess()) {
            throw IllegalStateException("Discord webhook returned HTTP ${response.status.value}")
        }
        logger.warn("Watchdog stale notification sent (lastPingAt={})", claim.lastPingAt)
        true
    } catch (e: Exception) {
        logger.warn("Watchdog stale notification failed: {}", e.message)
        try {
            releaseWatchdogNotifyClaim(claim.previousNotifiedAt)
        } catch (revertError: Exception) {
            logger.warn("Failed to revert watchdog notification claim: {}", revertError.message)
        }
        false
    }
}

/** 起動時に一度呼ぶ。1分ごとにWatchdogのpingを確認し、止まっていればDiscordへ通知する。 */
internal fun startWatchdogStaleNotifier(httpClient: HttpClient, scope: CoroutineScope, logger: Logger) {
    scope.launch {
        while (isActive) {
            try {
                notifyWatchdogIfStale(httpClient, logger)
            } catch (e: Exception) {
                logger.warn("Watchdog stale notification check failed: {}", e.message)
            }
            delay(WATCHDOG_NOTIFY_CHECK_INTERVAL_MS)
        }
    }
}
