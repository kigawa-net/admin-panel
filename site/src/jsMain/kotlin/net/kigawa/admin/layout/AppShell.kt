package net.kigawa.admin.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.varabyte.kobweb.compose.css.Cursor
import com.varabyte.kobweb.compose.css.FontSize
import com.varabyte.kobweb.compose.css.FontWeight
import com.varabyte.kobweb.compose.foundation.layout.Arrangement
import com.varabyte.kobweb.compose.foundation.layout.Column
import com.varabyte.kobweb.compose.foundation.layout.Row
import com.varabyte.kobweb.compose.ui.Modifier
import com.varabyte.kobweb.compose.ui.graphics.Colors
import com.varabyte.kobweb.compose.ui.modifiers.*
import com.varabyte.kobweb.core.rememberPageContext
import com.varabyte.kobweb.silk.components.text.SpanText
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.browser.localStorage
import kotlinx.browser.window
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import net.kigawa.admin.auth.AuthState
import net.kigawa.admin.auth.KeycloakAuthProvider
import net.kigawa.admin.auth.PagePermission
import net.kigawa.admin.auth.RbacPermissions
import net.kigawa.admin.auth.hasPermission
import net.kigawa.admin.integrations.ConsoleEntry
import net.kigawa.admin.integrations.ConsoleLink
import net.kigawa.admin.integrations.DeploymentEnvironment
import net.kigawa.admin.integrations.buildConsoleRootLink
import net.kigawa.admin.integrations.loadConsoleRegistryFromWindow
import net.kigawa.admin.organizations.Organization
import net.kigawa.admin.organizations.fetchMyOrganizations
import org.jetbrains.compose.web.css.Color
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.css.rgba
import kotlinx.coroutines.launch

/** admin-panel内のKobwebルート(Kobweb routerで遷移する)。 */
internal data class InternalNavItem(
    val label: String,
    val path: String,
    // 表示に必要な権限(issue #183)。nullなら全ログインユーザーに表示。
    // 表示制御はUX用であり、最終的な認可はサーバー側のRBACが行う。
    val permission: PagePermission? = null
)

/**
 * 外部Consoleへのランチャー(#257)。admin-panel内のrouteではないため
 * InternalNavItemと型で分離し、Kobweb routerの遷移対象に混ぜない。
 */
internal data class ConsoleNavItem(
    val entry: ConsoleEntry
)

private val NAV_ITEMS = listOf(
    InternalNavItem("ダッシュボード", "/"),
    InternalNavItem("ネットワークマップ", "/network-map", permission = PagePermission.VIEW_INFRASTRUCTURE),
    InternalNavItem("ユーザー管理", "/users", permission = PagePermission.MANAGE_USERS),
    InternalNavItem("組織管理", "/organizations", permission = PagePermission.VIEW_INFRASTRUCTURE),
    InternalNavItem("インフラ構成", "/infrastructure", permission = PagePermission.VIEW_INFRASTRUCTURE),
    InternalNavItem("GitHub App", "/github-app", permission = PagePermission.MANAGE_GITHUB_APP)
)

/** ログイン後の全ページを、常時表示のサイドナビゲーション付きレイアウトで包む。 */
@Composable
fun AppShell(
    rbac: RbacPermissions,
    accessToken: String,
    currentOrgId: String?,
    onOrgChange: (String?) -> Unit,
    authProvider: KeycloakAuthProvider,
    content: @Composable () -> Unit
) {
    val ctx = rememberPageContext()
    val currentPath = window.location.pathname
    var orgs by remember { mutableStateOf<List<Organization>>(emptyList()) }
    var orgLoading by remember { mutableStateOf(true) }
    val orgScope = rememberCoroutineScope()
    // アカウントメニュー用に認証状態を購読する
    val authState by authProvider.authState.collectAsState()
    val accountScope = rememberCoroutineScope()
    // 外部Consoleの信頼済み設定(#257)。未設定なら全disabledで表示される。
    val consoleEntries = remember { loadConsoleRegistryFromWindow() }

    // 組織一覧を取得してOrgSwitcher用に保持
    LaunchedEffect(accessToken) {
        orgLoading = true
        try {
            val httpClient = HttpClient(Js) {
                install(ContentNegotiation) {
                    json(Json { ignoreUnknownKeys = true })
                }
            }
            orgs = fetchMyOrganizations(httpClient, accessToken).organizations
        } catch (e: Exception) {
            // エラー時は空リスト
            orgs = emptyList()
        }
        orgLoading = false
    }

    Row(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .width(220.px)
                .fillMaxHeight()
                .backgroundColor(Colors.White)
                .boxShadow(offsetX = 2.px, offsetY = 0.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.08))
                .padding(topBottom = 16.px),
            verticalArrangement = Arrangement.spacedBy(2.px)
        ) {
            SpanText(
                "Admin Panel",
                modifier = Modifier
                    .fontSize(FontSize.Large)
                    .fontWeight(FontWeight.Bold)
                    .padding(leftRight = 20.px, bottom = 16.px)
            )

            // 組織切り替えセレクタ
            if (!orgLoading) {
                OrgSwitcher(
                    orgs = orgs,
                    currentOrgId = currentOrgId,
                    onOrgChange = onOrgChange
                )
            } else {
                SpanText("組織を読み込み中...", modifier = Modifier.padding(20.px).fontSize(FontSize.Small).color(Colors.Gray))
            }

            // 権限のないメニューは表示しない(表示制御はUX用。境界はサーバー側のRBAC)
            NAV_ITEMS.filter { it.permission == null || rbac.hasPermission(it.permission) }.forEach { item ->
                val active = currentPath == item.path
                val rowModifier = Modifier
                    .fillMaxWidth()
                    .padding(leftRight = 20.px, topBottom = 10.px)
                    .onClick { if (!active) ctx.router.navigateTo(item.path) }
                    .cursor(if (active) Cursor.Default else Cursor.Pointer)
                    .let { if (active) it.backgroundColor(rgba(42, 120, 214, 0.1)) else it }
                Row(modifier = rowModifier) {
                    SpanText(
                        item.label,
                        modifier = Modifier
                            .fontSize(FontSize.Small)
                            .color(if (active) Color("#2A78D6") else Colors.Black)
                            .fontWeight(if (active) FontWeight.Bold else FontWeight.Normal)
                    )
                }
            }

            // 外部Consoleランチャー(#257)。内部routeと違いKobweb routerを使わず、
            // 検証済みURLを新しいタブ(noopener noreferrer)で開く。
            // 未設定・無効・capability未公開はリンクにせず説明付きで無効表示する。
            ConsoleNavigation(
                items = consoleEntries.map { ConsoleNavItem(it) },
                rbac = rbac
            )

            // サイドバー下部のアカウントメニュー(Google式アカウント切替え)
            val accountState = authState as? AuthState.Authenticated
            if (accountState != null) {
                AccountSwitcher(
                    state = accountState,
                    onSwitch = { id ->
                        try {
                            authProvider.switchAccount(id)
                        } catch (e: Throwable) {
                            // 切替え失敗時は現状維持し、描画クラッシュさせない
                        }
                    },
                    onRemove = { id ->
                        try {
                            authProvider.removeAccount(id)
                        } catch (e: Throwable) {
                            // 削除失敗時は現状維持し、描画クラッシュさせない
                        }
                    },
                    onAddAccount = {
                        accountScope.launch {
                            try {
                                authProvider.startLogin(forceLogin = true)
                            } catch (e: Throwable) {
                                // ログイン開始失敗時は現状維持し、描画クラッシュさせない
                            }
                        }
                    },
                    onLogoutAll = {
                        try {
                            authProvider.logoutAll()
                        } catch (e: Throwable) {
                            // ログアウト失敗時は現状維持し、描画クラッシュさせない
                        }
                    }
                )
            }
        }
        Column(modifier = Modifier.fillMaxSize()) {
            content()
        }
    }
}