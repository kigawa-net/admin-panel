package net.kigawa.admin.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.varabyte.kobweb.compose.css.Cursor
import com.varabyte.kobweb.compose.css.FontSize
import com.varabyte.kobweb.compose.css.FontWeight
import com.varabyte.kobweb.compose.foundation.layout.Arrangement
import com.varabyte.kobweb.compose.foundation.layout.Column
import com.varabyte.kobweb.compose.foundation.layout.Row
import com.varabyte.kobweb.compose.ui.Alignment
import com.varabyte.kobweb.compose.ui.Modifier
import com.varabyte.kobweb.compose.ui.modifiers.*
import com.varabyte.kobweb.core.Page
import com.varabyte.kobweb.compose.ui.graphics.Colors
import com.varabyte.kobweb.core.rememberPageContext
import com.varabyte.kobweb.silk.components.forms.Button
import com.varabyte.kobweb.silk.components.text.SpanText
import net.kigawa.admin.auth.AuthGuard
import net.kigawa.admin.auth.RbacPermissions
import net.kigawa.admin.layout.AppShell
import kotlinx.browser.localStorage
import org.jetbrains.compose.web.css.*

@Page
@Composable
fun HomePage() {
    val ctx = rememberPageContext()
    // ダッシュボード(/)はログイン済みなら誰でも開ける。ロール未付与のユーザーでも
    // ここからログアウト・アカウント切替えに到達できるようにするため、ページ自体の
    // 権限チェックは置かず、権限が必要なカードを rbac で出し分ける(issue #183)。
    AuthGuard { state, logout, provider ->
        var currentOrgId by remember { mutableStateOf<String?>(localStorage.getItem("selectedOrgId")) }
        val onOrgChange: (String?) -> Unit = { orgId ->
            currentOrgId = orgId
            if (orgId != null) {
                localStorage.setItem("selectedOrgId", orgId)
            } else {
                localStorage.removeItem("selectedOrgId")
            }
        }
        AppShell(
            rbac = state.rbac,
            accessToken = state.accessToken,
            currentOrgId = currentOrgId,
            onOrgChange = onOrgChange,
            authProvider = provider
        ) {
            DashboardPage(
                username = state.username,
                rbac = state.rbac,
                onLogout = logout,
                onOpenNetworkMap = { ctx.router.navigateTo("/network-map") },
                onOpenUsers = { ctx.router.navigateTo("/users") },
                onOpenOrganizations = { ctx.router.navigateTo("/organizations") },
                onOpenGithubApp = { ctx.router.navigateTo("/github-app") },
                onOpenInfrastructure = { ctx.router.navigateTo("/infrastructure") }
            )
        }
    }
}

@Composable
private fun DashboardPage(
    username: String,
    rbac: RbacPermissions,
    onLogout: () -> Unit,
    onOpenNetworkMap: () -> Unit,
    onOpenUsers: () -> Unit,
    onOpenOrganizations: () -> Unit,
    onOpenGithubApp: () -> Unit,
    onOpenInfrastructure: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Top
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(leftRight = 24.px, topBottom = 16.px)
                .backgroundColor(Colors.White)
                .boxShadow(offsetX = 0.px, offsetY = 2.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.1)),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SpanText(
                "Admin Panel",
                modifier = Modifier
                    .fontSize(FontSize.XLarge)
                    .fontWeight(FontWeight.Bold)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.px)
            ) {
                SpanText(username)
                Button(onClick = { onLogout() }) {
                    SpanText("Logout")
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.px),
            verticalArrangement = Arrangement.spacedBy(24.px)
        ) {
            SpanText(
                "Dashboard",
                modifier = Modifier
                    .fontSize(FontSize.XXLarge)
                    .fontWeight(FontWeight.Bold)
            )
            SpanText("Welcome back, $username!")

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.px)
            ) {
                StatCard("Users", "0")
                StatCard("Sessions", "1")
                StatCard("Roles", "0")
            }

            // 閲覧系カード(サーバー側は viewer 以上を要求)は viewer 以上のみ表示する
            if (rbac.canViewInfrastructure) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.px)
                        .backgroundColor(Colors.White)
                        .borderRadius(8.px)
                        .boxShadow(offsetX = 0.px, offsetY = 2.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.08))
                        .onClick { onOpenNetworkMap() }
                        .cursor(Cursor.Pointer)
                ) {
                    SpanText(
                        "ネットワークマップ",
                        modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Medium)
                    )
                    SpanText(
                        "kigawa-net の機器構成を図で確認する",
                        modifier = Modifier.color(Colors.Gray)
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.px)
                        .backgroundColor(Colors.White)
                        .borderRadius(8.px)
                        .boxShadow(offsetX = 0.px, offsetY = 2.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.08))
                        .onClick { onOpenOrganizations() }
                        .cursor(Cursor.Pointer)
                ) {
                    SpanText(
                        "組織管理",
                        modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Medium)
                    )
                    SpanText(
                        "組織の作成・メンバー管理を行う(管理者は削除も可能)",
                        modifier = Modifier.color(Colors.Gray)
                    )
                }
            }

            // 権限カードは権限のあるユーザーだけ表示する(表示制御はUX用。
            // 最終的な認可はサーバー側のRBACが行う。issue #183)
            if (rbac.canManageUsers) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.px)
                        .backgroundColor(Colors.White)
                        .borderRadius(8.px)
                        .boxShadow(offsetX = 0.px, offsetY = 2.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.08))
                        .onClick { onOpenUsers() }
                        .cursor(Cursor.Pointer)
                ) {
                    SpanText(
                        "ユーザー管理",
                        modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Medium)
                    )
                    SpanText(
                        "Keycloakユーザーの作成・削除・パスワードリセットを行う",
                        modifier = Modifier.color(Colors.Gray)
                    )
                }
            }

            if (rbac.canManageGithubApp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.px)
                        .backgroundColor(Colors.White)
                        .borderRadius(8.px)
                        .boxShadow(offsetX = 0.px, offsetY = 2.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.08))
                        .onClick { onOpenGithubApp() }
                        .cursor(Cursor.Pointer)
                ) {
                    SpanText(
                        "GitHub App",
                        modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Medium)
                    )
                    SpanText(
                        "kigawa-net GitHub Appのインストールトークンを発行する",
                        modifier = Modifier.color(Colors.Gray)
                    )
                }
            }

            if (rbac.canViewInfrastructure) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.px)
                        .backgroundColor(Colors.White)
                        .borderRadius(8.px)
                        .boxShadow(offsetX = 0.px, offsetY = 2.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.08))
                        .onClick { onOpenInfrastructure() }
                        .cursor(Cursor.Pointer)
                ) {
                    SpanText(
                        "インフラ構成",
                        modifier = Modifier.fontWeight(FontWeight.Bold).fontSize(FontSize.Medium)
                    )
                    SpanText(
                        "物理ホストとVM(K8sノードを含む)の対応関係、各ノードの稼働状態を確認・操作する",
                        modifier = Modifier.color(Colors.Gray)
                    )
                }
            }
        }
    }
}

@Composable
private fun StatCard(title: String, value: String) {
    Column(
        modifier = Modifier
            .padding(24.px)
            .backgroundColor(Colors.White)
            .borderRadius(8.px)
            .boxShadow(offsetX = 0.px, offsetY = 2.px, blurRadius = 8.px, color = rgba(0, 0, 0, 0.08)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.px)
    ) {
        SpanText(
            value,
            modifier = Modifier
                .fontSize(3.cssRem)
                .fontWeight(FontWeight.Bold)
        )
        SpanText(
            title,
            modifier = Modifier
                .fontSize(FontSize.Medium)
                .color(Colors.Gray)
        )
    }
}
