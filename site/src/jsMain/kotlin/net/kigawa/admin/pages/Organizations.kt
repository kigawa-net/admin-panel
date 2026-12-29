package net.kigawa.admin.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.varabyte.kobweb.core.Page
import com.varabyte.kobweb.core.rememberPageContext
import kotlinx.browser.localStorage
import net.kigawa.admin.auth.AuthGuard
import net.kigawa.admin.auth.PagePermission
import net.kigawa.admin.layout.AppShell
import net.kigawa.admin.organizations.OrganizationPage

@Page("/organizations")
@Composable
fun OrganizationsRoute() {
    val ctx = rememberPageContext()
    // 組織管理はサーバー側の各APIが viewer 以上を要求するため、表示も viewer 以上に限る
    // (issue #183)。adminなら削除等も可能。組織スコープ(自分の組織のみ)はRBACと別概念で、
    // 非adminは自分の組織だけを扱う。
    AuthGuard(requirePermission = PagePermission.VIEW_INFRASTRUCTURE) { state, _, provider ->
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
            OrganizationPage(
                accessToken = state.accessToken,
                rbac = state.rbac,
                onBack = { ctx.router.navigateTo("/") }
            )
        }
    }
}
